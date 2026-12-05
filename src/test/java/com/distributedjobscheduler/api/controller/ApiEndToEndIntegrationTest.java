package com.distributedjobscheduler.api.controller;

import com.distributedjobscheduler.application.worker.ExecutionDispatcher;
import com.distributedjobscheduler.application.worker.RunClaimService;
import com.distributedjobscheduler.application.worker.WorkerInstanceId;
import com.distributedjobscheduler.application.worker.WorkerTestClockConfig;
import com.distributedjobscheduler.domain.model.ClaimedRun;
import com.distributedjobscheduler.infrastructure.metrics.QueueMetrics;
import com.distributedjobscheduler.infrastructure.persistence.WorkerRunRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MvcResult;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Full Slice 4 pipeline: HTTP ingestion -> idempotency -> worker claim/heartbeat ->
 * handler failure -> DLQ inspection -> replay -> successful re-execution ->
 * Prometheus/Actuator exposure.
 *
 * <p>The scheduler/worker loops are disabled in test configuration, so the test
 * drives claim/execute steps explicitly and pins the clock for deterministic
 * due-time and lease assertions.
 */
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureObservability
@Import(WorkerTestClockConfig.class)
class ApiEndToEndIntegrationTest extends ApiIntegrationTestSupport {

    private static final Instant NOW = WorkerTestClockConfig.FIXED_NOW;

    @Autowired
    private WorkerRunRepository workerRunRepository;

    @Autowired
    private WorkerInstanceId workerInstanceId;

    @Autowired
    private RunClaimService runClaimService;

    @Autowired
    private ExecutionDispatcher dispatcher;

    @Autowired
    private QueueMetrics queueMetrics;

    @Test
    void executesFailsToDlqReplaysAndExposesMetrics() throws Exception {
        Map<String, Object> body = oneOffPayload(NOW.minusSeconds(60), List.of());
        body.put("jobType", "SIMULATED_FAILURE");
        body.put("payload", Map.of("retryable", false));
        body.put("retryPolicy", Map.of(
                "maxRetries", 0,
                "backoffBaseMs", 1_000,
                "timeoutMs", 30_000));
        String requestBody = jsonBody(body);

        // 1. Idempotent ingestion: a replay returns the stored job, a changed body
        //    is rejected without inserting another row.
        MvcResult first = mockMvc.perform(jobRequest(requestBody, "e2e-key", "e2e-owner"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.jobType").value("SIMULATED_FAILURE"))
                .andExpect(jsonPath("$.retryPolicy.maxRetries").value(0))
                .andReturn();
        UUID jobId = UUID.fromString(json(first).get("id").asText());

        MvcResult replay = mockMvc.perform(jobRequest(requestBody, "e2e-key", "e2e-owner"))
                .andExpect(status().isCreated())
                .andReturn();
        assertThat(json(replay).get("id").asText()).isEqualTo(jobId.toString());

        Map<String, Object> conflicting = new LinkedHashMap<>(body);
        conflicting.put("jobType", "SIMULATED_FAILURE_V2");
        mockMvc.perform(jobRequest(jsonBody(conflicting), "e2e-key", "e2e-owner"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));

        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM jobs WHERE owner_id = 'e2e-owner'", Integer.class))
                .isEqualTo(1);

        UUID runId = jdbc.queryForObject(
                "SELECT id FROM job_runs WHERE job_id = ?", UUID.class, jobId);

        // 2. Claim ownership and prove the heartbeat fence rejects another worker.
        List<ClaimedRun> claimed = runClaimService.claimDueRuns(1);
        assertThat(claimed).hasSize(1);
        assertThat(claimed.get(0).run().id()).isEqualTo(runId);
        assertThat(claimed.get(0).run().attempt()).isEqualTo(1);

        assertThat(workerRunRepository.renewLease(
                runId, workerInstanceId.value(), Duration.ofSeconds(30), NOW.plusSeconds(5)))
                .isTrue();
        assertThat(workerRunRepository.renewLease(
                runId, "another-worker", Duration.ofSeconds(30), NOW.plusSeconds(5)))
                .isFalse();

        // 3. Execute through the real handler/dispatcher. The non-retryable payload
        //    routes the terminal failure straight to the DLQ.
        assertThat(dispatcher.submit(claimed.get(0))).isTrue();
        assertThat(awaitStatus(runId, "FAILED").get("failure_code"))
                .isEqualTo("SIMULATED_FAILURE");
        assertThat(runRow(runId).get("retryable")).isEqualTo(false);

        // 4. DLQ inspection is owner-scoped and exposes the failure metadata.
        mockMvc.perform(auth(get("/dlq"), token("e2e-owner")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].runId").value(runId.toString()))
                .andExpect(jsonPath("$.items[0].failureCode").value("SIMULATED_FAILURE"))
                .andExpect(jsonPath("$.items[0].retryable").value(false));

        // 5. Replay resets the run and writes the immutable audit trail.
        mockMvc.perform(auth(post("/dlq/" + runId + "/retry"), token("e2e-owner")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.attempt").value(0))
                .andExpect(jsonPath("$.previousFailureCode").value("SIMULATED_FAILURE"))
                .andExpect(jsonPath("$.previousAttempt").value(1));

        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM job_run_replays WHERE run_id = ?", Integer.class, runId))
                .isEqualTo(1);

        // 6. The replayed run is claimable again. Switch to a success handler so
        //    the test can prove the re-queued work actually completes.
        jdbc.update("UPDATE jobs SET job_type = 'NO_OP' WHERE id = ?", jobId);
        List<ClaimedRun> replayed = runClaimService.claimDueRuns(1);
        assertThat(replayed).hasSize(1);
        assertThat(replayed.get(0).run().id()).isEqualTo(runId);
        assertThat(replayed.get(0).run().attempt()).isEqualTo(1);

        assertThat(dispatcher.submit(replayed.get(0))).isTrue();
        assertThat(awaitStatus(runId, "SUCCEEDED").get("status")).isEqualTo("SUCCEEDED");
        assertThat(jobStatus(jobId)).isEqualTo("COMPLETED");

        Integer leakedLeases = jdbc.queryForObject(
                "SELECT COUNT(*) FROM job_runs WHERE lease_expires_at IS NOT NULL", Integer.class);
        assertThat(leakedLeases).isZero();

        // 7. Prometheus and Actuator expose the pipeline/leader signals.
        queueMetrics.refresh();
        mockMvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("job_runs_claimed_total")))
                .andExpect(content().string(containsString("job_runs_dlq_total")))
                .andExpect(content().string(containsString("job_runs_requeued_total")))
                .andExpect(content().string(containsString("job_runs_pending")))
                .andExpect(content().string(containsString("scheduler_is_leader")));

        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
        mockMvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk());
        mockMvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk());
    }

    private Map<String, Object> awaitStatus(UUID runId, String expected) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        Map<String, Object> row = null;
        while (System.nanoTime() < deadline) {
            row = runRow(runId);
            if (expected.equals(row.get("status"))) {
                return row;
            }
            Thread.sleep(25L);
        }
        fail("Run %s did not reach %s; last row was %s", runId, expected, row);
        return row;
    }
}
