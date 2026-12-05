package com.distributedjobscheduler.infrastructure.persistence;

import com.distributedjobscheduler.domain.JobStatus;

import java.util.UUID;

public record UpstreamJobState(
        UUID jobId,
        String ownerId,
        JobStatus jobStatus,
        boolean alreadyRan,
        boolean hasUnstartedRuns) {
}
