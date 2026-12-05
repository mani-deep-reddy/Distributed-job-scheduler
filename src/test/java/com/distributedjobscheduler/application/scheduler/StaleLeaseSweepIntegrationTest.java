package com.distributedjobscheduler.application.scheduler;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import static org.assertj.core.api.Assertions.assertThat;

class StaleLeaseSweepIntegrationTest extends AbstractSchedulerIntegrationTest {

    @Autowired
    private StaleLeaseSweepService staleLeaseSweepService;

    @Test
    void reclaimsExpiredLeaseWithoutBurningRetryBudget() {
        UUID jobId = insertOneOffJob("owner-stale", "job", NOW.minusSeconds(120), "ACTIVE");
        UUID runId = insertRun(
                jobId,
                NOW.minusSeconds(60),
                "RUNNING",
                1,
                "worker-1",
                NOW.minusSeconds(5));

        SweepSummary summary = staleLeaseSweepService.sweep();

        assertThat(summary.changed()).isEqualTo(1);
        Map<String, Object> row = runRow(runId);
        assertThat(row.get("status")).isEqualTo("PENDING");
        assertThat(row.get("attempt")).isEqualTo(0);
        assertThat(row.get("claimed_by_instance")).isNull();
        assertThat(row.get("lease_expires_at")).isNull();
        assertThat(row.get("failure_code")).isNull();
        assertThat(row.get("retryable")).isEqualTo(true);
        assertThat(((java.sql.Timestamp) row.get("next_run_at")).toInstant()).isEqualTo(NOW);
    }

    @Test
    void exhaustedRetriesGoToTerminalDlq() {
        UUID jobId = insertOneOffJob("owner-stale", "exhausted", NOW.minusSeconds(120), "ACTIVE", 3);
        UUID runId = insertRun(
                jobId,
                NOW.minusSeconds(60),
                "RUNNING",
                4,
                "worker-1",
                NOW.minusSeconds(5));

        staleLeaseSweepService.sweep();

        Map<String, Object> row = runRow(runId);
        assertThat(row.get("status")).isEqualTo("FAILED");
        assertThat(row.get("attempt")).isEqualTo(4);
        assertThat(row.get("failure_code")).isEqualTo("LEASE_EXPIRED");
        assertThat(row.get("retryable")).isEqualTo(false);
        assertThat(row.get("claimed_by_instance")).isNull();
        assertThat(row.get("lease_expires_at")).isNull();
        assertThat(((java.sql.Timestamp) row.get("finished_at")).toInstant()).isEqualTo(NOW);
    }

    @Test
    void activeLeaseIsNotReclaimed() {
        UUID jobId = insertOneOffJob("owner-stale", "active", NOW.minusSeconds(120), "ACTIVE");
        UUID runId = insertRun(
                jobId,
                NOW.minusSeconds(60),
                "RUNNING",
                1,
                "worker-1",
                NOW.plusSeconds(25));

        assertThat(staleLeaseSweepService.sweep().changed()).isZero();
        assertThat(runRow(runId).get("status")).isEqualTo("RUNNING");
    }
}
