package com.distributedjobscheduler.application.worker;

import com.distributedjobscheduler.application.worker.handler.JobExecutionResult;
import com.distributedjobscheduler.domain.model.ClaimedRun;
import com.distributedjobscheduler.domain.policy.JobFailureCode;
import com.distributedjobscheduler.domain.policy.JobStatus;
import com.distributedjobscheduler.domain.policy.RetryBackoffPolicy;
import com.distributedjobscheduler.domain.policy.ScheduleType;
import com.distributedjobscheduler.infrastructure.persistence.JobRepository;
import com.distributedjobscheduler.infrastructure.persistence.WorkerRunRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Persists handler outcomes under the worker's ownership fence.
 *
 * <p>Every write includes {@code status = 'RUNNING' AND claimed_by_instance = ...}.
 * A worker whose lease was reclaimed therefore commits zero rows and can never
 * overwrite a newer attempt. The transaction is short and never wraps handler
 * execution.
 */
@Service
public class RunOutcomeService {

    private static final int MAX_FAILURE_CODE_LENGTH = 64;
    private static final int MAX_FAILURE_REASON_LENGTH = 2_000;

    private final WorkerRunRepository runRepository;
    private final JobRepository jobRepository;
    private final RetryBackoffPolicy retryBackoffPolicy;
    private final WorkerInstanceId workerInstanceId;
    private final Clock clock;
    private final Counter succeeded;
    private final Counter retryScheduled;
    private final Counter failed;
    private final Counter leaseLost;

    public RunOutcomeService(
            WorkerRunRepository runRepository,
            JobRepository jobRepository,
            RetryBackoffPolicy retryBackoffPolicy,
            WorkerInstanceId workerInstanceId,
            Clock clock,
            MeterRegistry meterRegistry) {
        this.runRepository = runRepository;
        this.jobRepository = jobRepository;
        this.retryBackoffPolicy = retryBackoffPolicy;
        this.workerInstanceId = workerInstanceId;
        this.clock = clock;
        this.succeeded = Counter.builder("worker.runs.succeeded")
                .description("Runs that completed successfully on this worker")
                .register(meterRegistry);
        this.retryScheduled = Counter.builder("worker.runs.retry_scheduled")
                .description("Runs moved to RETRY_WAIT by this worker")
                .register(meterRegistry);
        this.failed = Counter.builder("worker.runs.failed")
                .description("Runs moved to terminal FAILED (DLQ) by this worker")
                .register(meterRegistry);
        this.leaseLost = Counter.builder("worker.runs.lease_lost")
                .description("Outcome writes rejected because the lease was reclaimed")
                .register(meterRegistry);
    }

    /**
     * @return {@code true} when the fenced write matched the owned attempt
     */
    @Transactional
    public boolean commit(ClaimedRun claimedRun, JobExecutionResult result) {
        Instant now = clock.instant();
        long durationMs = attemptDurationMs(claimedRun, now);

        if (result.success()) {
            boolean updated = runRepository.markSucceeded(
                    claimedRun.run().id(),
                    workerInstanceId.value(),
                    now,
                    durationMs,
                    result.resultSummary(),
                    now);
            if (updated) {
                completeOneOffJob(claimedRun, now);
                succeeded.increment();
            } else {
                leaseLost.increment();
            }
            return updated;
        }

        String failureCode = normalizeCode(result.failureCode());
        String failureReason = truncate(result.failureReason(), MAX_FAILURE_REASON_LENGTH);

        // attempt was incremented during claim, so attempt == 1 is the initial run
        // and maxRetries is the remaining retry budget.
        boolean retryAllowed = result.retryable()
                && claimedRun.run().attempt() <= claimedRun.retryPolicy().maxRetries();
        if (retryAllowed) {
            Duration delay = retryBackoffPolicy.delay(
                    claimedRun.priority(),
                    claimedRun.run().attempt(),
                    claimedRun.retryPolicy().backoffBaseMs());
            boolean updated = runRepository.markRetryWait(
                    claimedRun.run().id(),
                    workerInstanceId.value(),
                    now.plus(delay),
                    failureCode,
                    failureReason,
                    now);
            if (updated) {
                retryScheduled.increment();
            } else {
                leaseLost.increment();
            }
            return updated;
        }

        boolean updated = runRepository.markFailed(
                claimedRun.run().id(),
                workerInstanceId.value(),
                failureCode,
                failureReason,
                now,
                durationMs,
                now);
        if (updated) {
            failed.increment();
        } else {
            leaseLost.increment();
        }
        return updated;
    }

    private void completeOneOffJob(ClaimedRun claimedRun, Instant now) {
        if (claimedRun.scheduleType() != ScheduleType.ONE_OFF) {
            return;
        }
        // Expected-status update: a concurrent cancel/complete wins instead of
        // being overwritten by a stale success observation.
        jobRepository.updateStatus(
                claimedRun.run().jobId(),
                JobStatus.ACTIVE,
                JobStatus.COMPLETED,
                now);
    }

    private long attemptDurationMs(ClaimedRun claimedRun, Instant now) {
        Instant startedAt = claimedRun.run().startedAt();
        if (startedAt == null) {
            return 0L;
        }
        return Math.max(0L, Duration.between(startedAt, now).toMillis());
    }

    private String normalizeCode(String code) {
        if (code == null || code.isBlank()) {
            return JobFailureCode.HANDLER_FAILURE;
        }
        return truncate(code, MAX_FAILURE_CODE_LENGTH);
    }

    private String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }
}
