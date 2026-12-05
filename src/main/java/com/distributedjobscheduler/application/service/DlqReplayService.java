package com.distributedjobscheduler.application.service;

import com.distributedjobscheduler.application.exception.ReplayNotAllowedException;
import com.distributedjobscheduler.application.exception.RunNotFoundException;
import com.distributedjobscheduler.application.result.RunReplayResult;
import com.distributedjobscheduler.application.result.RunWithJob;
import com.distributedjobscheduler.application.support.Actor;
import com.distributedjobscheduler.domain.model.JobRun;
import com.distributedjobscheduler.domain.policy.JobRunStatus;
import com.distributedjobscheduler.domain.policy.JobStatus;
import com.distributedjobscheduler.domain.policy.ReplayPolicy;
import com.distributedjobscheduler.infrastructure.persistence.RunInspectionRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Controlled DLQ replay: {@code FAILED -> PENDING} with an immutable audit trail.
 *
 * <p>The status fence in {@link RunInspectionRepository#replayFailedRun} makes the
 * transition safe under concurrent operator retries. Failure codes that describe a
 * broken definition are rejected so replay cannot loop on the same invalid graph or
 * payload.
 */
@Service
public class DlqReplayService {

    private static final Logger log = LoggerFactory.getLogger(DlqReplayService.class);

    private final RunInspectionRepository runRepository;
    private final Clock clock;
    private final Counter requeued;

    public DlqReplayService(
            RunInspectionRepository runRepository,
            Clock clock,
            MeterRegistry meterRegistry) {
        this.runRepository = runRepository;
        this.clock = clock;
        this.requeued = Counter.builder("job.runs.requeued")
                .description("FAILED runs manually re-queued through the DLQ replay API")
                .register(meterRegistry);
    }

    @Transactional
    public RunReplayResult replay(UUID runId, Actor actor) {
        RunWithJob view = runRepository.findById(runId)
                .orElseThrow(() -> new RunNotFoundException(runId));
        if (!actor.admin() && !view.ownerId().equals(actor.ownerId())) {
            throw new AccessDeniedException("Access denied to run " + runId);
        }

        JobRun run = view.run();
        if (run.status() != JobRunStatus.FAILED) {
            throw new ReplayNotAllowedException(
                    runId,
                    "RUN_NOT_FAILED",
                    "Only FAILED runs can be replayed; run is " + run.status());
        }
        if (!ReplayPolicy.isReplayable(run.failureCode())) {
            throw new ReplayNotAllowedException(
                    runId,
                    "NON_RETRYABLE_FAILURE",
                    "Failure code " + run.failureCode()
                            + " describes a broken definition; fix the job before replaying");
        }
        // A cancelled/invalidated job is terminal: replaying its run would create
        // claimable work for a definition the owner explicitly retired.
        if (view.jobStatus() == JobStatus.CANCELLED || view.jobStatus() == JobStatus.INVALID) {
            throw new ReplayNotAllowedException(
                    runId,
                    "JOB_NOT_REPLAYABLE",
                    "Job is " + view.jobStatus() + " and cannot accept a replay");
        }

        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        // Fenced write: a second operator (or a scheduler transition) racing this
        // request yields zero rows instead of two replays of the same failure.
        if (!runRepository.replayFailedRun(runId, now)) {
            throw new ReplayNotAllowedException(
                    runId,
                    "REPLAY_CONFLICT",
                    "Run state changed concurrently; refresh the DLQ before retrying");
        }
        runRepository.insertReplayAudit(
                UUID.randomUUID(),
                runId,
                run.jobId(),
                actor.ownerId(),
                run.status(),
                run.failureCode(),
                run.attempt(),
                now);
        requeued.increment();

        // Structured re-queue trail: operators can correlate repeated replays with
        // the job/run/attempt/failure code without querying the audit table.
        log.info("Replayed run {} for job {} (attempt={}, failure={}) to PENDING",
                runId, run.jobId(), run.attempt(), run.failureCode());

        return new RunReplayResult(
                runId,
                run.jobId(),
                JobRunStatus.PENDING,
                0,
                run.failureCode(),
                run.attempt(),
                now);
    }
}
