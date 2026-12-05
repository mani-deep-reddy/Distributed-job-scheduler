package com.distributedjobscheduler.application;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record JobCursor(Instant createdAt, UUID id) {

    public JobCursor {
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        Objects.requireNonNull(id, "id must not be null");
    }
}
