package com.distributedjobscheduler.application.scheduler;

import com.distributedjobscheduler.infrastructure.config.SchedulerProperties;
import com.distributedjobscheduler.infrastructure.persistence.JobRepository;
import com.distributedjobscheduler.infrastructure.persistence.JobRunRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import static org.assertj.core.api.Assertions.assertThat;

class CronSweepIntegrationTest extends AbstractSchedulerIntegrationTest {

    @Autowired
    private CronSweepService cronSweepService;

    @Autowired
    private JobRepository jobRepository;

    @Autowired
    private JobRunRepository runRepository;

    @Test
    void materializesAllDueTicksAndRepeatedSweepsAreIdempotent() {
        UUID jobId = insertCronJob(
                "owner-cron",
                "cron-1",
                "*/5 * * * * *",
                "ACTIVE",
                NOW.minusSeconds(30),
                NOW.minusSeconds(30));

        SweepSummary first = cronSweepService.sweep();

        assertThat(first.changed()).isEqualTo(6);
        assertThat(runScheduledFors(jobId)).containsExactly(
                NOW.minusSeconds(25),
                NOW.minusSeconds(20),
                NOW.minusSeconds(15),
                NOW.minusSeconds(10),
                NOW.minusSeconds(5),
                NOW);

        SweepSummary second = cronSweepService.sweep();

        assertThat(second.changed()).isZero();
        assertThat(runScheduledFors(jobId)).hasSize(6);
    }

    @Test
    void pausedAndCancelledCronJobsAreNotMaterialized() {
        insertCronJob("owner-cron", "cron-paused", "*/5 * * * * *", "PAUSED",
                NOW.minusSeconds(30), NOW.minusSeconds(30));
        insertCronJob("owner-cron", "cron-cancelled", "*/5 * * * * *", "CANCELLED",
                NOW.minusSeconds(30), NOW.minusSeconds(30));

        assertThat(cronSweepService.sweep().changed()).isZero();
    }

    @Test
    void resumeAnchorDoesNotReplayPausedInterval() {
        UUID jobId = insertCronJob(
                "owner-cron",
                "cron-resume",
                "*/5 * * * * *",
                "ACTIVE",
                NOW.minusSeconds(3600),
                NOW.minusSeconds(10));
        insertRun(jobId, NOW.minusSeconds(3600), "SUCCEEDED", 1);

        SweepSummary summary = cronSweepService.sweep();

        assertThat(summary.changed()).isEqualTo(2);
        assertThat(runScheduledFors(jobId)).contains(
                NOW.minusSeconds(5),
                NOW);
    }

    @Test
    void catchUpCapDelaysButNeverSkipsTicks() {
        UUID jobId = insertCronJob(
                "owner-cron",
                "cron-cap",
                "*/5 * * * * *",
                "ACTIVE",
                NOW.minusSeconds(30),
                NOW.minusSeconds(30));

        CronSweepService capped = new CronSweepService(
                jobRepository,
                runRepository,
                cappedProperties(2),
                Clock.fixed(NOW, ZoneOffset.UTC));

        assertThat(capped.sweep().changed()).isEqualTo(2);
        assertThat(capped.sweep().changed()).isEqualTo(2);
        assertThat(capped.sweep().changed()).isEqualTo(2);
        assertThat(capped.sweep().changed()).isZero();

        assertThat(runScheduledFors(jobId)).containsExactly(
                NOW.minusSeconds(25),
                NOW.minusSeconds(20),
                NOW.minusSeconds(15),
                NOW.minusSeconds(10),
                NOW.minusSeconds(5),
                NOW);
    }

    private SchedulerProperties cappedProperties(int maxCatchupTicks) {
        return new SchedulerProperties(
                true,
                "test",
                new SchedulerProperties.Leader(Duration.ofSeconds(30), Duration.ofSeconds(5)),
                new SchedulerProperties.Sweep(
                        Duration.ofSeconds(1),
                        new SchedulerProperties.Cron(maxCatchupTicks)));
    }
}
