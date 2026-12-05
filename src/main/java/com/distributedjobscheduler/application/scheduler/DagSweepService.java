package com.distributedjobscheduler.application.scheduler;

import com.distributedjobscheduler.domain.model.DependencyEdge;
import com.distributedjobscheduler.domain.model.JobHeader;
import com.distributedjobscheduler.domain.model.JobRun;
import com.distributedjobscheduler.domain.policy.JobRunStatus;
import com.distributedjobscheduler.domain.policy.JobStatus;
import com.distributedjobscheduler.domain.policy.ScheduleType;
import com.distributedjobscheduler.infrastructure.persistence.JobDependencyRepository;
import com.distributedjobscheduler.infrastructure.persistence.JobRepository;
import com.distributedjobscheduler.infrastructure.persistence.JobRunRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/**
 * Resolves parent-only DAGs for unstarted runs.
 *
 * <p>Graph errors are classified distinctly so operators can tell a bad definition
 * (cycle/missing/invalid parent type) from a valid definition whose parent failed.
 * Only waiting runs are touched; a run that already started is never rewritten.
 */
@Service
public class DagSweepService {

    private final JobRepository jobRepository;
    private final JobDependencyRepository dependencyRepository;
    private final JobRunRepository runRepository;
    private final Clock clock;

    public DagSweepService(
            JobRepository jobRepository,
            JobDependencyRepository dependencyRepository,
            JobRunRepository runRepository,
            Clock clock) {
        this.jobRepository = jobRepository;
        this.dependencyRepository = dependencyRepository;
        this.runRepository = runRepository;
        this.clock = clock;
    }

    public SweepSummary sweep() {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);

        Map<UUID, JobHeader> jobsById = jobRepository.findAllHeaders().stream()
                .collect(Collectors.toMap(JobHeader::id, header -> header));
        Map<UUID, Set<UUID>> parentsByJob = dependencyRepository.findAllEdges().stream()
                .collect(Collectors.groupingBy(
                        DependencyEdge::jobId,
                        Collectors.mapping(DependencyEdge::dependsOnJobId, Collectors.toSet())));

        Set<UUID> cycleNodes = detectCycleNodes(parentsByJob);
        Set<UUID> downstreamOfCycle = descendantsOf(cycleNodes, parentsByJob);

        Set<UUID> missingParentJobs = new HashSet<>();
        Set<UUID> invalidParentTypeJobs = new HashSet<>();
        for (Map.Entry<UUID, Set<UUID>> entry : parentsByJob.entrySet()) {
            for (UUID parentId : entry.getValue()) {
                JobHeader parent = jobsById.get(parentId);
                if (parent == null) {
                    missingParentJobs.add(entry.getKey());
                } else if (parent.scheduleType() != ScheduleType.ONE_OFF) {
                    invalidParentTypeJobs.add(entry.getKey());
                }
            }
        }

        // Cycle members are invalid as job definitions even if their run was
        // already promoted; descendants are handled separately below.
        for (UUID cycleNode : cycleNodes) {
            jobRepository.invalidate(cycleNode, "CYCLE_DETECTED",
                    "Job participates in a dependency cycle", now);
        }

        List<JobRun> waitingRuns = runRepository.findByStatus(JobRunStatus.WAITING_DEPS);
        Set<UUID> parentIds = waitingRuns.stream()
                .flatMap(run -> parentsByJob.getOrDefault(run.jobId(), Set.of()).stream())
                .collect(Collectors.toSet());
        Map<UUID, List<JobRun>> runsByJob = runRepository.findByJobIds(parentIds).stream()
                .collect(Collectors.groupingBy(JobRun::jobId));

        int changed = 0;
        for (JobRun run : waitingRuns) {
            JobHeader job = jobsById.get(run.jobId());
            if (job == null) {
                continue;
            }
            changed += resolveRun(run, jobsById, parentsByJob, cycleNodes, downstreamOfCycle,
                    missingParentJobs, invalidParentTypeJobs, runsByJob, now);
        }
        return new SweepSummary(waitingRuns.size(), changed);
    }

    private int resolveRun(
            JobRun run,
            Map<UUID, JobHeader> jobsById,
            Map<UUID, Set<UUID>> parentsByJob,
            Set<UUID> cycleNodes,
            Set<UUID> downstreamOfCycle,
            Set<UUID> missingParentJobs,
            Set<UUID> invalidParentTypeJobs,
            Map<UUID, List<JobRun>> runsByJob,
            Instant now) {

        UUID jobId = run.jobId();

        // Classification order is intentional: root-cause graph errors win over
        // generic upstream failure so the DLQ retains the actionable failure code.
        if (cycleNodes.contains(jobId)) {
            return failGraphError(run, "CYCLE_DETECTED",
                    "Job participates in a dependency cycle", now);
        }
        if (missingParentJobs.contains(jobId)) {
            return failGraphError(run, "MISSING_DEPENDENCY",
                    "A referenced parent job does not exist", now);
        }
        if (invalidParentTypeJobs.contains(jobId)) {
            return failGraphError(run, "INVALID_DEPENDENCY_TYPE",
                    "Only ONE_OFF jobs may be upstream dependencies", now);
        }
        if (downstreamOfCycle.contains(jobId)) {
            return failRun(run, JobRunStatus.FAILED, "UPSTREAM_FAILED",
                    "An upstream job is part of a dependency cycle", now);
        }

        Set<UUID> parentIds = parentsByJob.getOrDefault(jobId, Set.of());
        if (parentIds.isEmpty()) {
            return promoteIfDue(run, now);
        }

        boolean anyFailed = false;
        boolean anyCancelled = false;
        boolean allSatisfied = true;

        for (UUID parentId : parentIds) {
            ParentOutcome outcome = parentOutcome(
                    parentId, jobsById.get(parentId), runsByJob.getOrDefault(parentId, List.of()));
            if (outcome == ParentOutcome.FAILED) {
                anyFailed = true;
            } else if (outcome == ParentOutcome.CANCELLED) {
                anyCancelled = true;
            } else if (outcome == ParentOutcome.PENDING) {
                allSatisfied = false;
            }
        }

        if (anyFailed) {
            return failRun(run, JobRunStatus.FAILED, "UPSTREAM_FAILED",
                    "An upstream parent run failed", now);
        }
        if (anyCancelled) {
            return failRun(run, JobRunStatus.CANCELLED, "UPSTREAM_CANCELLED",
                    "An upstream parent was cancelled", now);
        }
        if (!allSatisfied) {
            return 0;
        }
        return promoteIfDue(run, now);
    }

    private int failGraphError(JobRun run, String code, String reason, Instant now) {
        boolean jobChanged = jobRepository.invalidate(run.jobId(), code, reason, now);
        boolean runChanged = runRepository.transitionWaitingRun(
                run.id(), JobRunStatus.FAILED, run.nextRunAt(), code, reason, false, now, now);
        return (jobChanged ? 1 : 0) + (runChanged ? 1 : 0);
    }

    private int failRun(
            JobRun run,
            JobRunStatus target,
            String code,
            String reason,
            Instant now) {
        // Upstream outcomes are run-level: the dependent job definition itself may
        // still be valid, so its status is intentionally left ACTIVE.
        return runRepository.transitionWaitingRun(
                run.id(), target, run.nextRunAt(), code, reason, false, now, now) ? 1 : 0;
    }

    private int promoteIfDue(JobRun run, Instant now) {
        // A satisfied graph is not enough: a future scheduled_for must not be pulled
        // forward into the claimable queue.
        if (run.scheduledFor().isAfter(now)) {
            return 0;
        }
        // GREATEST(scheduled_for, NOW()): a late-satisfied run is claimable now,
        // never with a next_run_at in the past.
        return runRepository.transitionWaitingRun(
                run.id(), JobRunStatus.PENDING, now, null, null, true, null, now) ? 1 : 0;
    }

    private ParentOutcome parentOutcome(UUID parentId, JobHeader parent, List<JobRun> runs) {
        if (parent == null) {
            // Should be caught by missingParentJobs; treat as a failure defensively.
            return ParentOutcome.FAILED;
        }

        // A succeeded run wins over a later cancellation/failure: cancellation must
        // not retroactively block a child that was already unblockable.
        boolean succeeded = parent.status() == JobStatus.COMPLETED
                || runs.stream().anyMatch(run -> run.status() == JobRunStatus.SUCCEEDED);
        if (succeeded) {
            return ParentOutcome.SATISFIED;
        }

        boolean failed = parent.status() == JobStatus.INVALID
                || runs.stream().anyMatch(run -> run.status() == JobRunStatus.FAILED);
        if (failed) {
            return ParentOutcome.FAILED;
        }

        boolean cancelled = parent.status() == JobStatus.CANCELLED
                || runs.stream().anyMatch(run -> run.status() == JobRunStatus.CANCELLED);
        if (cancelled) {
            return ParentOutcome.CANCELLED;
        }

        return ParentOutcome.PENDING;
    }

    /**
     * Returns every node that participates in a cycle.
     *
     * <p>DFS back edges identify cycle membership precisely, so only root-cause
     * nodes get {@code CYCLE_DETECTED}; descendants are classified separately.
     */
    private Set<UUID> detectCycleNodes(Map<UUID, Set<UUID>> parentsByJob) {
        Map<UUID, VisitState> states = new HashMap<>();
        Deque<UUID> path = new ArrayDeque<>();
        Set<UUID> cycleNodes = new HashSet<>();

        for (UUID node : parentsByJob.keySet()) {
            if (states.getOrDefault(node, VisitState.UNVISITED) == VisitState.UNVISITED) {
                visit(node, parentsByJob, states, path, cycleNodes);
            }
        }
        return cycleNodes;
    }

    private void visit(
            UUID node,
            Map<UUID, Set<UUID>> parentsByJob,
            Map<UUID, VisitState> states,
            Deque<UUID> path,
            Set<UUID> cycleNodes) {

        states.put(node, VisitState.VISITING);
        path.addLast(node);

        for (UUID parent : parentsByJob.getOrDefault(node, Set.of())) {
            VisitState state = states.getOrDefault(parent, VisitState.UNVISITED);
            if (state == VisitState.VISITING) {
                // Back edge: all nodes from the parent's position on the current
                // path through this node belong to the cycle.
                boolean inCycle = false;
                for (UUID onPath : path) {
                    if (onPath.equals(parent)) {
                        inCycle = true;
                    }
                    if (inCycle) {
                        cycleNodes.add(onPath);
                    }
                }
            } else if (state == VisitState.UNVISITED) {
                visit(parent, parentsByJob, states, path, cycleNodes);
            }
        }

        path.removeLast();
        states.put(node, VisitState.DONE);
    }

    private Set<UUID> descendantsOf(Set<UUID> roots, Map<UUID, Set<UUID>> parentsByJob) {
        if (roots.isEmpty()) {
            return Set.of();
        }

        Map<UUID, Set<UUID>> childrenByParent = new HashMap<>();
        for (Map.Entry<UUID, Set<UUID>> entry : parentsByJob.entrySet()) {
            for (UUID parent : entry.getValue()) {
                childrenByParent.computeIfAbsent(parent, ignored -> new HashSet<>())
                        .add(entry.getKey());
            }
        }

        Set<UUID> visited = new HashSet<>();
        Deque<UUID> queue = new ArrayDeque<>(roots);
        while (!queue.isEmpty()) {
            UUID node = queue.removeFirst();
            for (UUID child : childrenByParent.getOrDefault(node, Set.of())) {
                if (visited.add(child)) {
                    queue.addLast(child);
                }
            }
        }

        // Roots already received CYCLE_DETECTED; this set is only for downstream.
        visited.removeAll(roots);
        return visited;
    }

    private enum ParentOutcome {
        SATISFIED,
        FAILED,
        CANCELLED,
        PENDING
    }

    private enum VisitState {
        UNVISITED,
        VISITING,
        DONE
    }
}
