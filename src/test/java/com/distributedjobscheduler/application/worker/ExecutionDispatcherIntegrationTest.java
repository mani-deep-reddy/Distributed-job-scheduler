package com.distributedjobscheduler.application.worker;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

class ExecutionDispatcherIntegrationTest extends AbstractWorkerIntegrationTest {

    @Autowired
    private ExecutionDispatcher dispatcher;

    @Autowired
    private WorkerInstanceId workerInstanceId;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void noOpHandlerSucceeds() throws Exception {
        UUID runId = runningRun("NO_OP", "{}", 3_000L, 3);

        assertThat(dispatcher.submit(claimedRun(runId))).isTrue();

        Map<String, Object> row = awaitStatus(runId, "SUCCEEDED", Duration.ofSeconds(5));
        assertThat(row.get("claimed_by_instance")).isNull();
        assertThat(row.get("lease_expires_at")).isNull();
        assertThat(objectMapper.readTree(resultSummary(runId)).path("status").asText())
                .isEqualTo("ok");
    }

    @Test
    void simulatedFailureSchedulesRetryWait() throws Exception {
        UUID runId = runningRun(
                "SIMULATED_FAILURE", "{\"retryable\":true}", 3_000L, 3);

        assertThat(dispatcher.submit(claimedRun(runId))).isTrue();

        Map<String, Object> row = awaitStatus(runId, "RETRY_WAIT", Duration.ofSeconds(5));
        assertThat(row.get("failure_code")).isEqualTo("SIMULATED_FAILURE");
        assertThat(row.get("retryable")).isEqualTo(true);
        assertThat(row.get("attempt")).isEqualTo(1);
    }

    @Test
    void slowHandlerTimesOutAndSchedulesRetry() throws Exception {
        UUID runId = runningRun(
                "SIMULATED_SLOW", "{\"sleepMs\":5000}", 100L, 3);

        assertThat(dispatcher.submit(claimedRun(runId))).isTrue();

        Map<String, Object> row = awaitStatus(runId, "RETRY_WAIT", Duration.ofSeconds(5));
        assertThat(row.get("failure_code")).isEqualTo("EXECUTION_TIMEOUT");
        assertThat(row.get("retryable")).isEqualTo(true);
    }

    @Test
    void unknownHandlerMovesToTerminalDlq() throws Exception {
        UUID runId = runningRun("MISSING_HANDLER", "{}", 3_000L, 3);

        assertThat(dispatcher.submit(claimedRun(runId))).isTrue();

        Map<String, Object> row = awaitStatus(runId, "FAILED", Duration.ofSeconds(5));
        assertThat(row.get("failure_code")).isEqualTo("HANDLER_NOT_FOUND");
        assertThat(row.get("retryable")).isEqualTo(false);
    }

    @Test
    void nonRetryableHandlerFailureMovesToDlq() throws Exception {
        UUID runId = runningRun(
                "SIMULATED_FAILURE", "{\"retryable\":false}", 3_000L, 3);

        assertThat(dispatcher.submit(claimedRun(runId))).isTrue();

        Map<String, Object> row = awaitStatus(runId, "FAILED", Duration.ofSeconds(5));
        assertThat(row.get("failure_code")).isEqualTo("SIMULATED_FAILURE");
        assertThat(row.get("retryable")).isEqualTo(false);
    }

    private UUID runningRun(String jobType, String payloadJson, long timeoutMs, int maxRetries) {
        UUID jobId = insertOneOffJob(
                jobType, payloadJson, "HIGH", maxRetries, 1_000L, timeoutMs, "ACTIVE");
        return insertRunningRun(
                jobId, 1, workerInstanceId.value(), NOW.minusSeconds(1), NOW.plusSeconds(30));
    }

    private Map<String, Object> awaitStatus(UUID runId, String expected, Duration timeout)
            throws InterruptedException {

        long deadline = System.nanoTime() + timeout.toNanos();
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

    private String resultSummary(UUID runId) {
        return jdbc.queryForObject(
                "SELECT result_summary::text FROM job_runs WHERE id = ?", String.class, runId);
    }
}
