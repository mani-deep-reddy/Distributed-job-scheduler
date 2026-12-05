package com.distributedjobscheduler.infrastructure.persistence;

import com.distributedjobscheduler.domain.policy.JobStatus;
import java.util.UUID;

/**
 * Snapshot of an upstream parent used by cancellation.
 *
 * <p>{@code alreadyRan} covers started/completed parents that must be reported but
 * never mutated; {@code hasUnstartedRuns} identifies parents eligible for cascade.
 */
public record UpstreamJobState(
        UUID jobId,
        String ownerId,
        JobStatus jobStatus,
        boolean alreadyRan,
        boolean hasUnstartedRuns) {
}
