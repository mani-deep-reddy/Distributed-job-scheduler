package com.distributedjobscheduler.application.service;

import com.distributedjobscheduler.application.exception.CancelConflictException;
import com.distributedjobscheduler.application.exception.DependencyNotSatisfiedException;
import com.distributedjobscheduler.application.result.CancelJobResult;
import com.distributedjobscheduler.application.result.JobWithDependencies;
import com.distributedjobscheduler.application.result.TriggerJobResult;
import com.distributedjobscheduler.application.support.Actor;
import com.distributedjobscheduler.domain.model.Job;
import com.distributedjobscheduler.domain.model.JobRun;
import com.distributedjobscheduler.domain.policy.JobStatus;
import com.distributedjobscheduler.infrastructure.persistence.JobDependencyRepository;
import com.distributedjobscheduler.infrastructure.persistence.JobRepository;
import com.distributedjobscheduler.infrastructure.persistence.JobRunRepository;
import com.distributedjobscheduler.infrastructure.persistence.UpstreamJobState;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Control-plane use cases for existing jobs.
 *
 * <p>Every public method is transactional and re-reads the job through
 * {@link JobAccess}, so ownership is enforced before any mutation. Status writes
 * are fenced on the status that was read to detect concurrent transitions.
 */
@Service
public class JobControlService {

    static final String UPSTREAM_CANCELLED = "UPSTREAM_CANCELLED";

    private final JobAccess jobAccess;
    private final JobRepository jobRepository;
    private final JobDependencyRepository dependencyRepository;
    private final JobRunRepository runRepository;
    private final Clock clock;

    public JobControlService(
            JobAccess jobAccess,
            JobRepository jobRepository,
            JobDependencyRepository dependencyRepository,
            JobRunRepository runRepository,
            Clock clock) {
        this.jobAccess = jobAccess;
        this.jobRepository = jobRepository;
        this.dependencyRepository = dependencyRepository;
        this.runRepository = runRepository;
        this.clock = clock;
    }

    @Transactional
    public JobWithDependencies pause(UUID jobId, Actor actor) {
        Job job = jobAccess.require(jobId, actor);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        // Domain guard rejects ONE_OFF and non-ACTIVE states; the SQL update below
        // only succeeds if the row still has the status we just read.
        Job paused = job.pause(now);
        requireStatusUpdate(job, paused, now);
        return withDependencies(paused);
    }

    @Transactional
    public JobWithDependencies resume(UUID jobId, Actor actor) {
        Job job = jobAccess.require(jobId, actor);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Job resumed = job.resume(now);
        requireStatusUpdate(job, resumed, now);
        return withDependencies(resumed);
    }

    @Transactional
    public TriggerJobResult trigger(UUID jobId, Actor actor) {
        Job job = jobAccess.require(jobId, actor);
        // Triggering is a control action on an active definition; paused,
        // cancelled, and invalid jobs must be resumed/recreated first.
        if (job.status() != JobStatus.ACTIVE) {
            throw new IllegalStateException(
                    "Only ACTIVE jobs can be triggered; job is " + job.status());
        }

        // Upstream must have succeeded (or the job must be COMPLETED) before an
        // ad-hoc run is allowed; missing parents count as unsatisfied.
        List<UUID> unsatisfied = dependencyRepository.findUnsatisfiedUpstreamJobIds(jobId);
        if (!unsatisfied.isEmpty()) {
            throw new DependencyNotSatisfiedException(unsatisfied);
        }

        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        JobRun run = JobRun.initial(
                UUID.randomUUID(),
                job.id(),
                now,
                false,
                now);
        try {
            runRepository.insert(run);
        } catch (DuplicateKeyException e) {
            // UNIQUE(job_id, scheduled_for) protects against duplicated immediate
            // triggers that land in the same microsecond.
            throw new IllegalStateException(
                    "An immediate run already exists for this instant");
        }
        return new TriggerJobResult(job, run);
    }

    @Transactional
    public CancelJobResult cancel(UUID jobId, boolean cascade, Actor actor) {
        Job job = jobAccess.require(jobId, actor);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);

        // Classify upstream before mutating anything. "Already ran" parents are
        // reported but never modified; only ACTIVE/PAUSED parents with unstarted
        // runs are eligible for cascade cancellation.
        List<UpstreamJobState> upstreamStates = dependencyRepository.findUpstreamStates(jobId);
        List<UUID> alreadyRan = upstreamStates.stream()
                .filter(UpstreamJobState::alreadyRan)
                .map(UpstreamJobState::jobId)
                .toList();
        List<UpstreamJobState> unstartedUpstream = upstreamStates.stream()
                .filter(state -> !state.alreadyRan())
                .filter(UpstreamJobState::hasUnstartedRuns)
                .filter(state -> state.jobStatus() == JobStatus.ACTIVE
                        || state.jobStatus() == JobStatus.PAUSED)
                .toList();

        // cascade=false is deliberately non-destructive: refuse the request rather
        // than silently cancelling parents the caller did not opt into.
        if (!cascade && !unstartedUpstream.isEmpty()) {
            throw new CancelConflictException(unstartedUpstream.stream()
                    .map(UpstreamJobState::jobId)
                    .toList());
        }

        Set<UUID> cancelledJobIds = new LinkedHashSet<>();
        List<String> notes = new ArrayList<>();
        cancelledJobIds.add(job.id());

        if (cascade) {
            cancelUnstartedUpstream(job, unstartedUpstream, now, cancelledJobIds, notes);
        }

        // Cancel the requested job last so a mid-cascade failure cannot leave its
        // parents cancelled without the target reaching a terminal state.
        Job cancelled = job.cancel(now);
        requireStatusUpdate(job, cancelled, now);
        int cancelledRuns = runRepository.cancelUnstarted(job.id(), null, null, now);
        notes.add("Cancelled target job and " + cancelledRuns + " unstarted run(s).");

        if (!alreadyRan.isEmpty()) {
            notes.add(alreadyRan.size()
                    + " upstream job(s) already ran or are running and were not modified.");
        }

        return new CancelJobResult(
                job.id(),
                JobStatus.CANCELLED,
                List.copyOf(cancelledJobIds),
                alreadyRan,
                notes);
    }

    private void cancelUnstartedUpstream(
            Job target,
            List<UpstreamJobState> unstartedUpstream,
            Instant now,
            Set<UUID> cancelledJobIds,
            List<String> notes) {

        for (UpstreamJobState state : unstartedUpstream) {
            // Cascade must not cross tenant boundaries even when a dependency edge
            // points at another owner's job.
            if (!state.ownerId().equals(target.ownerId())) {
                notes.add("Upstream job " + state.jobId()
                        + " belongs to another owner and was not cancelled.");
                continue;
            }

            Job upstream = jobRepository.findById(state.jobId()).orElse(null);
            if (upstream == null) {
                continue;
            }

            Job cancelledUpstream = upstream.cancel(now);
            // Fenced write: if another request moved the parent first, report it in
            // notes instead of overwriting the newer state.
            if (!jobRepository.updateStatus(
                    upstream.id(),
                    upstream.status(),
                    cancelledUpstream.status(),
                    now)) {
                notes.add("Upstream job " + upstream.id()
                        + " changed state concurrently and was not cancelled.");
                continue;
            }

            runRepository.cancelUnstarted(
                    upstream.id(),
                    UPSTREAM_CANCELLED,
                    "Upstream job cancelled as part of cascade",
                    now);
            cancelledJobIds.add(upstream.id());
        }
    }

    private void requireStatusUpdate(Job current, Job target, Instant now) {
        // Compare-and-set on the observed source status; zero rows means a
        // concurrent transition won, so the caller must retry against fresh state.
        if (!jobRepository.updateStatus(
                current.id(),
                current.status(),
                target.status(),
                now)) {
            throw new IllegalStateException(
                    "Job " + current.id() + " changed state concurrently");
        }
    }

    private JobWithDependencies withDependencies(Job job) {
        return new JobWithDependencies(job, dependencyRepository.findDependsOn(job.id()));
    }
}
