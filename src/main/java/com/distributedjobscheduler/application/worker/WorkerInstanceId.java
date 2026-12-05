package com.distributedjobscheduler.application.worker;

import java.util.Objects;

/**
 * Stable identity for this process in run claiming and lease fencing.
 *
 * <p>The database column is {@code VARCHAR(128)}, so the value is bounded here
 * before it reaches SQL.
 */
public record WorkerInstanceId(String value) {

    public WorkerInstanceId {
        Objects.requireNonNull(value, "value must not be null");
        if (value.isBlank()) {
            throw new IllegalArgumentException("instance id must not be blank");
        }
        if (value.length() > 128) {
            throw new IllegalArgumentException("instance id must be at most 128 characters");
        }
    }
}
