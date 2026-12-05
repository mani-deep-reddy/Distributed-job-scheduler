package com.distributedjobscheduler.application.service;

import com.distributedjobscheduler.application.exception.JobNotFoundException;
import com.distributedjobscheduler.application.support.Actor;
import com.distributedjobscheduler.domain.model.Job;
import com.distributedjobscheduler.infrastructure.persistence.JobRepository;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

/**
 * Central authorization check for job-scoped use cases.
 *
 * <p>Keeping unknown-job (404) and cross-owner (403) handling in one place stops
 * individual endpoints from accidentally leaking another tenant's job existence.
 */
@Component
public class JobAccess {

    private final JobRepository jobRepository;

    public JobAccess(JobRepository jobRepository) {
        this.jobRepository = jobRepository;
    }

    public Job require(UUID jobId, Actor actor) {
        Job job = jobRepository.findById(jobId)
                .orElseThrow(() -> new JobNotFoundException(jobId));
        if (!actor.admin() && !job.ownerId().equals(actor.ownerId())) {
            throw new AccessDeniedException("Access denied to job " + jobId);
        }
        return job;
    }
}
