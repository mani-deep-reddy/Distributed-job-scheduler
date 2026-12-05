package com.distributedjobscheduler.application.scheduler;

import java.util.Objects;

/**
 * Stable identity for this process in leader-election and future worker fencing.
 *
 * <p>The database column is {@code VARCHAR(128)}, so the value is bounded here
 * before it reaches SQL.
 */
public record SchedulerInstanceId(String value) {

    public SchedulerInstanceId {
        Objects.requireNonNull(value, "value must not be null");
        if (value.isBlank()) {
            throw new IllegalArgumentException("instance id must not be blank");
        }
        if (value.length() > 128) {
            throw new IllegalArgumentException("instance id must be at most 128 characters");
        }
    }
}
