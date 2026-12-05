package com.distributedjobscheduler.application.service;

import com.distributedjobscheduler.application.exception.RunNotFoundException;
import com.distributedjobscheduler.application.result.RunPageResult;
import com.distributedjobscheduler.application.result.RunWithJob;
import com.distributedjobscheduler.application.support.Actor;
import com.distributedjobscheduler.application.support.RunCursor;
import com.distributedjobscheduler.application.support.RunCursorCodec;
import com.distributedjobscheduler.domain.policy.JobRunStatus;
import com.distributedjobscheduler.infrastructure.persistence.RunInspectionRepository;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read-only run and DLQ projections.
 *
 * <p>All feeds fetch {@code limit + 1} rows to derive {@code hasMore} without a
 * COUNT(*), and use the same {@code (created_at DESC, id DESC)} keyset so deep
 * pages stay stable while new runs are inserted.
 */
@Service
public class RunQueryService {

    private final RunInspectionRepository runRepository;
    private final JobAccess jobAccess;

    public RunQueryService(
            RunInspectionRepository runRepository,
            JobAccess jobAccess) {
        this.runRepository = runRepository;
        this.jobAccess = jobAccess;
    }

    @Transactional(readOnly = true)
    public RunWithJob getRun(UUID runId, Actor actor) {
        RunWithJob run = runRepository.findById(runId)
                .orElseThrow(() -> new RunNotFoundException(runId));
        // Unknown runs are 404, but an existing run owned by someone else is a
        // 403 so the ownership contract matches the other job-scoped endpoints.
        if (!actor.admin() && !run.ownerId().equals(actor.ownerId())) {
            throw new AccessDeniedException("Access denied to run " + runId);
        }
        return run;
    }

    /**
     * Lists runs for one job after the caller passes the job-level ownership
     * check, so an outsider cannot infer run activity by guessing a job id.
     */
    @Transactional(readOnly = true)
    public RunPageResult listJobRuns(
            UUID jobId,
            JobRunStatus status,
            RunCursor cursor,
            int limit,
            Actor actor) {

        jobAccess.require(jobId, actor);
        List<RunWithJob> runs = runRepository.findRunsPage(jobId, status, cursor, limit + 1);
        return toPage(runs, limit);
    }

    /**
     * DLQ feed scoped to the caller's owner unless the token carries the operator
     * role. The repository applies the owner predicate in SQL.
     */
    @Transactional(readOnly = true)
    public RunPageResult listDlq(Actor actor, RunCursor cursor, int limit) {
        String ownerFilter = actor.admin() ? null : actor.ownerId();
        List<RunWithJob> runs = runRepository.findDlqPage(ownerFilter, cursor, limit + 1);
        return toPage(runs, limit);
    }

    private RunPageResult toPage(List<RunWithJob> fetched, int limit) {
        boolean hasMore = fetched.size() > limit;
        List<RunWithJob> page = hasMore ? fetched.subList(0, limit) : fetched;

        String nextCursor = null;
        if (hasMore && !page.isEmpty()) {
            RunWithJob last = page.get(page.size() - 1);
            nextCursor = RunCursorCodec.encode(
                    new RunCursor(last.run().createdAt(), last.run().id()));
        }
        return new RunPageResult(page, nextCursor, hasMore);
    }
}
