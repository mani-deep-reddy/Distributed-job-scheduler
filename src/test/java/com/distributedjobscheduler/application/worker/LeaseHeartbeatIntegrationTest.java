package com.distributedjobscheduler.application.worker;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import static org.assertj.core.api.Assertions.assertThat;

class LeaseHeartbeatIntegrationTest extends AbstractWorkerIntegrationTest {

    @Autowired
    private LeaseHeartbeatManager heartbeatManager;

    @Autowired
    private WorkerInstanceId workerInstanceId;

    @Test
    void renewsLeaseAndHeartbeatForOwnedRun() {
        UUID jobId = insertJob();
        UUID runId = insertRunningRun(
                jobId, 1, workerInstanceId.value(), NOW.minusSeconds(20), NOW.minusSeconds(10));
        AtomicBoolean lost = new AtomicBoolean(false);
        heartbeatManager.register(runId, () -> lost.set(true));

        try {
            heartbeatManager.renewActiveLeases();

            assertThat(lost).isFalse();
            Map<String, Object> row = runRow(runId);
            assertThat(((java.sql.Timestamp) row.get("lease_expires_at")).toInstant())
                    .isEqualTo(NOW.plus(Duration.ofMinutes(20)));
            assertThat(((java.sql.Timestamp) row.get("heartbeat_at")).toInstant()).isEqualTo(NOW);
            assertThat(heartbeatManager.activeLeaseCount()).isEqualTo(1);
        } finally {
            heartbeatManager.unregister(runId);
        }
    }

    @Test
    void lostLeaseInterruptsLocalTask() {
        UUID jobId = insertJob();
        UUID runId = insertRunningRun(
                jobId, 1, "another-worker", NOW.minusSeconds(20), NOW.minusSeconds(10));
        AtomicBoolean interrupted = new AtomicBoolean(false);
        heartbeatManager.register(runId, () -> interrupted.set(true));

        heartbeatManager.renewActiveLeases();

        assertThat(interrupted).isTrue();
        assertThat(heartbeatManager.activeLeaseCount()).isZero();
    }

    @Test
    void unregisterStopsRenewalAndLossCallback() {
        UUID jobId = insertJob();
        UUID runId = insertRunningRun(
                jobId, 1, workerInstanceId.value(), NOW.minusSeconds(20), NOW.minusSeconds(10));
        AtomicBoolean lost = new AtomicBoolean(false);
        heartbeatManager.register(runId, () -> lost.set(true));
        heartbeatManager.unregister(runId);

        heartbeatManager.renewActiveLeases();

        assertThat(lost).isFalse();
        assertThat(((java.sql.Timestamp) runRow(runId).get("lease_expires_at")).toInstant())
                .isEqualTo(NOW.minusSeconds(10));
    }

    private UUID insertJob() {
        return insertOneOffJob("NO_OP", "{}", "HIGH", 3, 1_000L, 30_000L, "ACTIVE");
    }
}
