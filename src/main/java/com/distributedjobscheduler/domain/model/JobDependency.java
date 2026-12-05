package com.distributedjobscheduler.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record JobDependency(UUID jobId, UUID dependsOnJobId, Instant createdAt) {

    public JobDependency {
        Objects.requireNonNull(jobId, "jobId must not be null");
        Objects.requireNonNull(dependsOnJobId, "dependsOnJobId must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        // Self-edges can never be satisfied; reject them at the model boundary
        // (the database also enforces this with chk_no_self_dependency).
        if (jobId.equals(dependsOnJobId)) {
            throw new IllegalArgumentException("A job cannot depend on itself");
        }
    }
}
