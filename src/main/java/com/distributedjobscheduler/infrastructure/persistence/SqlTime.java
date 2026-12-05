package com.distributedjobscheduler.infrastructure.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

/**
 * Converts between {@link Instant} and the UTC {@link OffsetDateTime} the JDBC
 * driver expects, keeping timestamp precision consistent across all repositories.
 */
final class SqlTime {

    private SqlTime() {
    }

    static OffsetDateTime toOffsetDateTime(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    static Instant toInstant(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }
}
