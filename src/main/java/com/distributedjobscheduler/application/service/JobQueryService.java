package com.distributedjobscheduler.application.service;

import com.distributedjobscheduler.application.result.JobPageResult;
import com.distributedjobscheduler.application.result.JobWithDependencies;
import com.distributedjobscheduler.application.support.Actor;
import com.distributedjobscheduler.application.support.JobCursor;
import com.distributedjobscheduler.application.support.JobCursorCodec;
import com.distributedjobscheduler.domain.model.Job;
import com.distributedjobscheduler.infrastructure.persistence.JobDependencyRepository;
import com.distributedjobscheduler.infrastructure.persistence.JobRepository;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read-only job projections.
 *
 * <p>Listing uses keyset pagination on {@code (created_at DESC, id DESC)} instead
 * of OFFSET so deep pages do not rescan earlier rows.
 */
@Service
public class JobQueryService {

    private final JobRepository jobRepository;
    private final JobDependencyRepository dependencyRepository;
    private final JobAccess jobAccess;

    public JobQueryService(
            JobRepository jobRepository,
            JobDependencyRepository dependencyRepository,
            JobAccess jobAccess) {
        this.jobRepository = jobRepository;
        this.dependencyRepository = dependencyRepository;
        this.jobAccess = jobAccess;
    }

    @Transactional(readOnly = true)
    public JobWithDependencies getJob(UUID jobId, Actor actor) {
        Job job = jobAccess.require(jobId, actor);
        return new JobWithDependencies(job, dependencyRepository.findDependsOn(jobId));
    }

    @Transactional(readOnly = true)
    public JobPageResult listJobs(Actor actor, JobCursor cursor, int limit) {
        // Admin listing spans owners; regular callers are filtered in SQL so the
        // owner scope is never lost by later in-memory processing.
        String ownerFilter = actor.admin() ? null : actor.ownerId();
        // Fetch limit + 1 to learn whether another page exists without COUNT(*).
        List<Job> jobs = jobRepository.findPage(
                ownerFilter,
                cursor == null ? null : cursor.createdAt(),
                cursor == null ? null : cursor.id(),
                limit + 1);

        boolean hasMore = jobs.size() > limit;
        List<Job> page = hasMore ? jobs.subList(0, limit) : jobs;

        Map<UUID, List<UUID>> dependencies = dependencyRepository.findDependsOnByJobIds(
                page.stream().map(Job::id).toList());

        // One batched dependency lookup avoids an N+1 query per listed job.
        List<JobWithDependencies> items = page.stream()
                .map(job -> new JobWithDependencies(
                        job,
                        dependencies.getOrDefault(job.id(), List.of())))
                .toList();

        String nextCursor = null;
        if (hasMore && !page.isEmpty()) {
            Job last = page.get(page.size() - 1);
            nextCursor = JobCursorCodec.encode(new JobCursor(last.createdAt(), last.id()));
        }

        return new JobPageResult(items, nextCursor, hasMore);
    }
}
