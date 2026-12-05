package com.distributedjobscheduler.domain.model;

import java.util.Objects;
import java.util.UUID;

/**
 * One parent-only DAG edge: {@code jobId} depends on {@code dependsOnJobId}.
 *
 * <p>The parent side intentionally has no hard foreign key, so a missing parent is
 * a valid edge shape that the scheduler classifies asynchronously.
 */
public record DependencyEdge(UUID jobId, UUID dependsOnJobId) {

    public DependencyEdge {
        Objects.requireNonNull(jobId, "jobId must not be null");
        Objects.requireNonNull(dependsOnJobId, "dependsOnJobId must not be null");
        if (jobId.equals(dependsOnJobId)) {
            throw new IllegalArgumentException("A job cannot depend on itself");
        }
    }
}
