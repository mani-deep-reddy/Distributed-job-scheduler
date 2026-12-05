package com.distributedjobscheduler.application.support;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Keyset position for job listing. The id tie-breaker makes the order total even
 * when several jobs share the same {@code created_at}.
 */
public record JobCursor(Instant createdAt, UUID id) {

    public JobCursor {
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        Objects.requireNonNull(id, "id must not be null");
    }
}
