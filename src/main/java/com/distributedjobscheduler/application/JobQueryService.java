package com.distributedjobscheduler.application;

import com.distributedjobscheduler.domain.Job;
import com.distributedjobscheduler.infrastructure.persistence.JobDependencyRepository;
import com.distributedjobscheduler.infrastructure.persistence.JobRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;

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
        String ownerFilter = actor.admin() ? null : actor.ownerId();
        List<Job> jobs = jobRepository.findPage(
                ownerFilter,
                cursor == null ? null : cursor.createdAt(),
                cursor == null ? null : cursor.id(),
                limit + 1);

        boolean hasMore = jobs.size() > limit;
        List<Job> page = hasMore ? jobs.subList(0, limit) : jobs;

        Map<UUID, List<UUID>> dependencies = dependencyRepository.findDependsOnByJobIds(
                page.stream().map(Job::id).toList());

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
