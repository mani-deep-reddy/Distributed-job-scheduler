package com.distributedjobscheduler.application.worker;

import com.distributedjobscheduler.application.worker.handler.JobExecutionResult;
import com.distributedjobscheduler.domain.model.ClaimedRun;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import static org.assertj.core.api.Assertions.assertThat;
import static com.fasterxml.jackson.databind.node.JsonNodeFactory.instance;

class RunOutcomeIntegrationTest extends AbstractWorkerIntegrationTest {

    @Autowired
    private RunOutcomeService outcomeService;

    @Autowired
    private WorkerInstanceId workerInstanceId;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void successCompletesRunAndOneOffJob() throws Exception {
        UUID jobId = insertJob("HIGH", 3, 1_000L);
        UUID runId = insertRunningRun(
                jobId, 1, workerInstanceId.value(), NOW.minusSeconds(2), NOW.plusSeconds(30));
        ClaimedRun claimedRun = claimedRun(runId);

        boolean committed = outcomeService.commit(
                claimedRun,
                JobExecutionResult.success(instance.objectNode().put("ok", true)));

        assertThat(committed).isTrue();
        Map<String, Object> row = runRow(runId);
        assertThat(row.get("status")).isEqualTo("SUCCEEDED");
        assertThat(((java.sql.Timestamp) row.get("finished_at")).toInstant()).isEqualTo(NOW);
        assertThat(((Number) row.get("duration_ms")).longValue()).isGreaterThanOrEqualTo(2_000L);
        assertThat(row.get("claimed_by_instance")).isNull();
        assertThat(row.get("lease_expires_at")).isNull();
        assertThat(row.get("heartbeat_at")).isNull();
        assertThat(row.get("retryable")).isEqualTo(false);
        assertThat(objectMapper.readTree(resultSummary(runId)).path("ok").asBoolean()).isTrue();
        assertThat(jobStatus(jobId)).isEqualTo("COMPLETED");
    }

    @Test
    void retryableFailureSchedulesJitteredRetryWait() {
        UUID jobId = insertJob("HIGH", 3, 1_000L);
        UUID runId = insertRunningRun(
                jobId, 1, workerInstanceId.value(), NOW.minusSeconds(1), NOW.plusSeconds(30));

        boolean committed = outcomeService.commit(
                claimedRun(runId),
                JobExecutionResult.failure("TRANSIENT", "downstream unavailable", true));

        assertThat(committed).isTrue();
        Map<String, Object> row = runRow(runId);
        assertThat(row.get("status")).isEqualTo("RETRY_WAIT");
        assertThat(row.get("attempt")).isEqualTo(1);
        assertThat(((java.sql.Timestamp) row.get("next_run_at")).toInstant())
                .isEqualTo(NOW.plusSeconds(1));
        assertThat(row.get("failure_code")).isEqualTo("TRANSIENT");
        assertThat(row.get("failure_reason")).isEqualTo("downstream unavailable");
        assertThat(row.get("retryable")).isEqualTo(true);
        assertThat(row.get("claimed_by_instance")).isNull();
        assertThat(row.get("lease_expires_at")).isNull();
        assertThat(row.get("heartbeat_at")).isNull();
        assertThat(row.get("finished_at")).isNull();
    }

    @Test
    void exhaustedRetryBudgetMovesToTerminalDlq() {
        UUID jobId = insertJob("HIGH", 3, 1_000L);
        UUID runId = insertRunningRun(
                jobId, 4, workerInstanceId.value(), NOW.minusSeconds(3), NOW.plusSeconds(30));

        boolean committed = outcomeService.commit(
                claimedRun(runId),
                JobExecutionResult.failure("TRANSIENT", "still failing", true));

        assertThat(committed).isTrue();
        Map<String, Object> row = runRow(runId);
        assertThat(row.get("status")).isEqualTo("FAILED");
        assertThat(row.get("attempt")).isEqualTo(4);
        assertThat(row.get("retryable")).isEqualTo(false);
        assertThat(row.get("failure_code")).isEqualTo("TRANSIENT");
        assertThat(row.get("finished_at")).isNotNull();
        assertThat(row.get("claimed_by_instance")).isNull();
        assertThat(row.get("lease_expires_at")).isNull();
        assertThat(row.get("heartbeat_at")).isNull();
    }

    @Test
    void nonRetryableFailureMovesStraightToDlq() {
        UUID jobId = insertJob("HIGH", 3, 1_000L);
        UUID runId = insertRunningRun(
                jobId, 1, workerInstanceId.value(), NOW.minusSeconds(1), NOW.plusSeconds(30));

        boolean committed = outcomeService.commit(
                claimedRun(runId),
                JobExecutionResult.failure("INVALID_PAYLOAD", "bad shape", false));

        assertThat(committed).isTrue();
        Map<String, Object> row = runRow(runId);
        assertThat(row.get("status")).isEqualTo("FAILED");
        assertThat(row.get("attempt")).isEqualTo(1);
        assertThat(row.get("retryable")).isEqualTo(false);
        assertThat(row.get("failure_code")).isEqualTo("INVALID_PAYLOAD");
    }

    @Test
    void reclaimedLeaseCannotOverwriteNewerAttempt() {
        UUID jobId = insertJob("HIGH", 3, 1_000L);
        UUID runId = insertRunningRun(
                jobId, 1, "another-worker", NOW.minusSeconds(1), NOW.plusSeconds(30));

        boolean committed = outcomeService.commit(
                claimedRun(runId),
                JobExecutionResult.success(instance.objectNode()));

        assertThat(committed).isFalse();
        Map<String, Object> row = runRow(runId);
        assertThat(row.get("status")).isEqualTo("RUNNING");
        assertThat(row.get("claimed_by_instance")).isEqualTo("another-worker");
        assertThat(row.get("finished_at")).isNull();
        assertThat(jobStatus(jobId)).isEqualTo("ACTIVE");
    }

    private UUID insertJob(String priority, int maxRetries, long backoffBaseMs) {
        return insertOneOffJob(
                "NO_OP", "{\"value\":1}", priority, maxRetries, backoffBaseMs, 30_000L, "ACTIVE");
    }

    private String resultSummary(UUID runId) {
        return jdbc.queryForObject(
                "SELECT result_summary::text FROM job_runs WHERE id = ?", String.class, runId);
    }
}
