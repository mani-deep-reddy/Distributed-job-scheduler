package com.distributedjobscheduler.application;

import com.distributedjobscheduler.domain.Job;
import com.distributedjobscheduler.infrastructure.persistence.JobRepository;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

import java.util.UUID;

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
