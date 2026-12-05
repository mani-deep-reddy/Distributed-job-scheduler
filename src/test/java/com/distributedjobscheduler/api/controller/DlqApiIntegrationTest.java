package com.distributedjobscheduler.api.controller;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class DlqApiIntegrationTest extends ApiIntegrationTestSupport {

    @Autowired
    private MeterRegistry meterRegistry;

    @Test
    void dlqIsOwnerScopedAndAdminCanSeeAllTenants() throws Exception {
        UUID ownerAJob = createOneOff("dlq-owner-a", "dlq-a");
        UUID ownerARun = insertFailedRun(
                ownerAJob, RUN_AT.plusSeconds(1), "HANDLER_FAILURE", "boom", 1);

        UUID ownerBJob = createOneOff("dlq-owner-b", "dlq-b");
        UUID ownerBRun = insertFailedRun(
                ownerBJob, RUN_AT.plusSeconds(1), "EXECUTION_TIMEOUT", "timeout", 2);

        mockMvc.perform(auth(get("/dlq"), token("dlq-owner-a")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].runId").value(ownerARun.toString()))
                .andExpect(jsonPath("$.items[0].failureCode").value("HANDLER_FAILURE"))
                .andExpect(jsonPath("$.items[0].retryable").value(false))
                .andExpect(jsonPath("$.hasMore").value(false));

        mockMvc.perform(auth(get("/dlq"), adminToken("dlq-operator")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[?(@.runId == '" + ownerARun + "')]").exists())
                .andExpect(jsonPath("$.items[?(@.runId == '" + ownerBRun + "')]").exists());
    }

    @Test
    void dlqUsesCursorPaginationOrderedNewestFirst() throws Exception {
        UUID jobId = createOneOff("dlq-page", "dlq-page");
        UUID first = insertFailedRun(
                jobId, RUN_AT.plusSeconds(1), "HANDLER_FAILURE", "first", 1);
        UUID second = insertFailedRun(
                jobId, RUN_AT.plusSeconds(2), "HANDLER_FAILURE", "second", 2);
        UUID third = insertFailedRun(
                jobId, RUN_AT.plusSeconds(3), "HANDLER_FAILURE", "third", 3);

        MvcResult pageOne = mockMvc.perform(auth(get("/dlq").param("limit", "2"),
                        token("dlq-page")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.hasMore").value(true))
                .andExpect(jsonPath("$.items[0].runId").value(third.toString()))
                .andExpect(jsonPath("$.items[1].runId").value(second.toString()))
                .andReturn();

        String cursor = json(pageOne).get("nextCursor").asText();
        assertThat(cursor).isNotBlank();

        mockMvc.perform(auth(get("/dlq")
                        .param("limit", "2")
                        .param("cursor", cursor),
                        token("dlq-page")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].runId").value(first.toString()))
                .andExpect(jsonPath("$.hasMore").value(false));
    }

    @Test
    void rejectsInvalidDlqCursorAndLimit() throws Exception {
        mockMvc.perform(auth(get("/dlq").param("cursor", "%%%"), token("dlq-owner")))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("INVALID_CURSOR"));

        mockMvc.perform(auth(get("/dlq").param("limit", "0"), token("dlq-owner")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_LIMIT"));
    }

    @Test
    void jobRunHistorySupportsStatusFilterAndOwnerScoping() throws Exception {
        UUID jobId = createOneOff("dlq-job-runs", "dlq-job-runs");
        UUID failedRun = insertFailedRun(
                jobId, RUN_AT.plusSeconds(1), "HANDLER_FAILURE", "boom", 1);

        mockMvc.perform(auth(get("/jobs/" + jobId + "/runs").param("status", "FAILED"),
                        token("dlq-job-runs")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].runId").value(failedRun.toString()))
                .andExpect(jsonPath("$.items[0].jobType").value("EMAIL"));

        mockMvc.perform(auth(get("/jobs/" + jobId + "/runs"), token("dlq-job-runs")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2));

        mockMvc.perform(auth(get("/jobs/" + jobId + "/runs"), token("dlq-other")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        mockMvc.perform(auth(get("/jobs/" + UUID.randomUUID() + "/runs"),
                        token("dlq-job-runs")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("JOB_NOT_FOUND"));
    }

    @Test
    void inspectsAndReplaysEligibleFailedRun() throws Exception {
        UUID jobId = createOneOff("dlq-replay", "dlq-replay");
        UUID runId = insertFailedRun(
                jobId, RUN_AT.plusSeconds(1), "HANDLER_FAILURE", "downstream boom", 2);

        mockMvc.perform(auth(get("/runs/" + runId), token("dlq-replay")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.runId").value(runId.toString()))
                .andExpect(jsonPath("$.jobId").value(jobId.toString()))
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.attempt").value(2));

        mockMvc.perform(auth(post("/runs/" + runId + "/retry"), token("dlq-replay")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.runId").value(runId.toString()))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.attempt").value(0))
                .andExpect(jsonPath("$.previousFailureCode").value("HANDLER_FAILURE"))
                .andExpect(jsonPath("$.previousAttempt").value(2));

        Map<String, Object> row = runRow(runId);
        assertThat(row.get("status")).isEqualTo("PENDING");
        assertThat(row.get("attempt")).isEqualTo(0);
        assertThat(row.get("failure_code")).isNull();
        assertThat(row.get("failure_reason")).isNull();
        assertThat(row.get("claimed_by_instance")).isNull();
        assertThat(row.get("lease_expires_at")).isNull();
        assertThat(row.get("retryable")).isEqualTo(true);

        Map<String, Object> audit = jdbc.queryForMap("""
                SELECT replayed_by, previous_status, previous_failure_code, previous_attempt
                FROM job_run_replays
                WHERE run_id = ?
                """, runId);
        assertThat(audit.get("replayed_by")).isEqualTo("dlq-replay");
        assertThat(audit.get("previous_status")).isEqualTo("FAILED");
        assertThat(audit.get("previous_failure_code")).isEqualTo("HANDLER_FAILURE");
        assertThat(audit.get("previous_attempt")).isEqualTo(2);

        assertThat(meterRegistry.get("job.runs.requeued").counter().count()).isEqualTo(1.0);

        // A second replay is now an illegal transition, not a duplicate re-queue.
        mockMvc.perform(auth(post("/dlq/" + runId + "/retry"), token("dlq-replay")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RUN_NOT_FAILED"));
    }

    @Test
    void rejectsNonReplayableFailureAndDeadJob() throws Exception {
        UUID graphJob = createOneOff("dlq-reject", "dlq-reject-graph");
        UUID graphRun = insertFailedRun(
                graphJob, RUN_AT.plusSeconds(1), "CYCLE_DETECTED", "cycle", 1);

        mockMvc.perform(auth(post("/runs/" + graphRun + "/retry"), token("dlq-reject")))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("NON_RETRYABLE_FAILURE"))
                .andExpect(jsonPath("$.runId").value(graphRun.toString()));

        UUID cancelledJob = createOneOff("dlq-reject", "dlq-reject-cancelled");
        UUID cancelledRun = insertFailedRun(
                cancelledJob, RUN_AT.plusSeconds(1), "HANDLER_FAILURE", "boom", 1);
        jdbc.update("UPDATE jobs SET status = 'CANCELLED' WHERE id = ?", cancelledJob);

        mockMvc.perform(auth(post("/runs/" + cancelledRun + "/retry"), token("dlq-reject")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("JOB_NOT_REPLAYABLE"));
    }

    @Test
    void rejectsUnknownAndCrossOwnerRuns() throws Exception {
        UUID jobId = createOneOff("dlq-scope", "dlq-scope");
        UUID runId = insertFailedRun(
                jobId, RUN_AT.plusSeconds(1), "HANDLER_FAILURE", "boom", 1);

        mockMvc.perform(auth(post("/runs/" + UUID.randomUUID() + "/retry"),
                        token("dlq-scope")))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("RUN_NOT_FOUND"));

        mockMvc.perform(auth(get("/runs/" + runId), token("dlq-other")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        mockMvc.perform(auth(post("/dlq/" + runId + "/retry"), token("dlq-other")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }
}
