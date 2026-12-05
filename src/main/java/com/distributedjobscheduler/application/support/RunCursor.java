package com.distributedjobscheduler.application.support;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Keyset position for run feeds.
 *
 * <p>Both job-run history and the DLQ order by {@code (created_at DESC, id DESC)},
 * so one cursor shape works for both and guarantees stable deep pagination.
 */
public record RunCursor(Instant createdAt, UUID id) {

    public RunCursor {
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        Objects.requireNonNull(id, "id must not be null");
    }
}
