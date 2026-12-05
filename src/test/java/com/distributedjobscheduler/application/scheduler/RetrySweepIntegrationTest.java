package com.distributedjobscheduler.application.scheduler;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import static org.assertj.core.api.Assertions.assertThat;

class RetrySweepIntegrationTest extends AbstractSchedulerIntegrationTest {

    @Autowired
    private RetrySweepService retrySweepService;

    @Test
    void promotesOnlyDueRetryWaitsWithoutChangingAttempt() {
        UUID jobId = insertOneOffJob("owner-retry", "job", NOW.minusSeconds(120), "ACTIVE");
        UUID due = insertRun(jobId, NOW.minusSeconds(60), "RETRY_WAIT", 1);
        UUID future = insertRun(jobId, NOW.plusSeconds(60), "RETRY_WAIT", 1);

        SweepSummary summary = retrySweepService.sweep();

        assertThat(summary.changed()).isEqualTo(1);
        assertThat(runRow(due).get("status")).isEqualTo("PENDING");
        assertThat(runRow(due).get("attempt")).isEqualTo(1);
        assertThat(runRow(future).get("status")).isEqualTo("RETRY_WAIT");
    }
}
