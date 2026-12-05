package com.distributedjobscheduler.domain.model;

import com.distributedjobscheduler.domain.policy.JobRunStatus;
import com.distributedjobscheduler.domain.policy.JobStatus;
import com.distributedjobscheduler.domain.policy.Priority;
import com.distributedjobscheduler.domain.policy.RetryPolicy;
import com.distributedjobscheduler.domain.policy.ScheduleType;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JobDomainTest {

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void oneOffJobsCannotBePaused() {
        assertThatThrownBy(() -> oneOff(JobStatus.ACTIVE).pause(NOW))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void cronJobsPauseAndResumeOnlyFromValidStates() {
        Job paused = cron(JobStatus.ACTIVE).pause(NOW);
        assertThat(paused.status()).isEqualTo(JobStatus.PAUSED);

        assertThatThrownBy(() -> paused.pause(NOW))
                .isInstanceOf(IllegalStateException.class);

        Job resumed = paused.resume(NOW);
        assertThat(resumed.status()).isEqualTo(JobStatus.ACTIVE);

        assertThatThrownBy(() -> resumed.resume(NOW))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void cancelIsAllowedFromActiveAndPausedOnly() {
        assertThat(oneOff(JobStatus.ACTIVE).cancel(NOW).status())
                .isEqualTo(JobStatus.CANCELLED);
        assertThat(cron(JobStatus.PAUSED).cancel(NOW).status())
                .isEqualTo(JobStatus.CANCELLED);

        assertThatThrownBy(() -> oneOff(JobStatus.COMPLETED).cancel(NOW))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> oneOff(JobStatus.CANCELLED).cancel(NOW))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void initialRunIsPendingWithoutDependenciesAndWaitingWithThem() {
        JobRun pending = JobRun.initial(UUID.randomUUID(), UUID.randomUUID(), NOW, false, NOW);
        assertThat(pending.status()).isEqualTo(JobRunStatus.PENDING);
        assertThat(pending.nextRunAt()).isEqualTo(NOW);
        assertThat(pending.attempt()).isZero();
        assertThat(pending.retryable()).isTrue();

        JobRun waiting = JobRun.initial(UUID.randomUUID(), UUID.randomUUID(), NOW, true, NOW);
        assertThat(waiting.status()).isEqualTo(JobRunStatus.WAITING_DEPS);
        assertThat(waiting.nextRunAt()).isEqualTo(NOW);
    }

    @Test
    void onlyUnstartedRunsCanBeCancelled() {
        JobRun pending = JobRun.initial(UUID.randomUUID(), UUID.randomUUID(), NOW, false, NOW);
        JobRun cancelled = pending.cancel("UPSTREAM_CANCELLED", "upstream cancelled", NOW);
        assertThat(cancelled.status()).isEqualTo(JobRunStatus.CANCELLED);
        assertThat(cancelled.failureCode()).isEqualTo("UPSTREAM_CANCELLED");
        assertThat(cancelled.retryable()).isFalse();

        assertThatThrownBy(() -> run(JobRunStatus.RUNNING).cancel(null, null, NOW))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> run(JobRunStatus.SUCCEEDED).cancel(null, null, NOW))
                .isInstanceOf(IllegalStateException.class);
    }

    private Job oneOff(JobStatus status) {
        return new Job(
                UUID.randomUUID(),
                "owner-a",
                "key",
                "EMAIL",
                MAPPER.createObjectNode(),
                ScheduleType.ONE_OFF,
                NOW,
                null,
                Priority.MEDIUM,
                RetryPolicy.DEFAULT,
                status,
                null,
                null,
                NOW,
                NOW);
    }

    private Job cron(JobStatus status) {
        return new Job(
                UUID.randomUUID(),
                "owner-a",
                "key",
                "EMAIL",
                MAPPER.createObjectNode(),
                ScheduleType.CRON,
                null,
                "*/5 * * * * *",
                Priority.MEDIUM,
                RetryPolicy.DEFAULT,
                status,
                null,
                null,
                NOW,
                NOW);
    }

    private JobRun run(JobRunStatus status) {
        return new JobRun(
                UUID.randomUUID(),
                UUID.randomUUID(),
                NOW,
                NOW,
                status,
                0,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                true,
                NOW,
                NOW);
    }
}
