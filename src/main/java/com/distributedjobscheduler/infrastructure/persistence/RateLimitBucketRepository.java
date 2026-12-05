package com.distributedjobscheduler.infrastructure.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Atomic fixed-window counters for API rate limiting.
 *
 * <p>The upsert both rotates an expired window and increments the current one in a
 * single statement, so concurrent requests cannot lose counts or create two rows
 * for the same bucket.
 */
@Repository
public class RateLimitBucketRepository {

    private final NamedParameterJdbcTemplate jdbc;

    public RateLimitBucketRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public BucketSnapshot consume(String bucketKey, Instant windowStart, Instant now) {
        List<BucketSnapshot> rows = jdbc.query("""
                INSERT INTO rate_limit_buckets (
                    bucket_key, window_started_at, request_count, updated_at
                ) VALUES (
                    :bucketKey, :windowStart, 1, :now
                )
                ON CONFLICT (bucket_key) DO UPDATE
                SET request_count = CASE
                        WHEN rate_limit_buckets.window_started_at = EXCLUDED.window_started_at
                        THEN rate_limit_buckets.request_count + 1
                        ELSE 1
                    END,
                    window_started_at = EXCLUDED.window_started_at,
                    updated_at = EXCLUDED.updated_at
                RETURNING request_count, window_started_at
                """,
                new MapSqlParameterSource()
                        .addValue("bucketKey", bucketKey)
                        .addValue("windowStart", SqlTime.toOffsetDateTime(windowStart))
                        .addValue("now", SqlTime.toOffsetDateTime(now)),
                (rs, rowNum) -> new BucketSnapshot(
                        rs.getLong("request_count"),
                        SqlTime.toInstant(
                                rs.getObject("window_started_at", OffsetDateTime.class))));
        return rows.get(0);
    }

    public record BucketSnapshot(long requestCount, Instant windowStartedAt) {
    }
}
