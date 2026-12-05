package com.distributedjobscheduler.domain.model;

import com.distributedjobscheduler.domain.policy.JobStatus;
import com.distributedjobscheduler.domain.policy.ScheduleType;
import java.util.Objects;
import java.util.UUID;

/**
 * Lightweight job projection used by DAG sweeps.
 *
 * <p>Loading the full {@link Job} would deserialize every bounded payload just to
 * inspect schedule type and lifecycle state, which the sweep does not need.
 */
public record JobHeader(
        UUID id,
        String ownerId,
        ScheduleType scheduleType,
        JobStatus status) {

    public JobHeader {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(ownerId, "ownerId must not be null");
        Objects.requireNonNull(scheduleType, "scheduleType must not be null");
        Objects.requireNonNull(status, "status must not be null");
    }
}
