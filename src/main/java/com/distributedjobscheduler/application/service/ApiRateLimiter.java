package com.distributedjobscheduler.application.service;

import com.distributedjobscheduler.application.exception.RateLimitExceededException;
import com.distributedjobscheduler.infrastructure.config.RateLimitProperties;
import com.distributedjobscheduler.infrastructure.persistence.RateLimitBucketRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Service;

/**
 * Fixed-window ingestion rate limiter.
 *
 * <p>The window is aligned to epoch boundaries so every worker in the cluster
 * computes the same bucket for the same request; the counter upsert is atomic, so
 * no in-process state is required.
 */
@Service
public class ApiRateLimiter {

    private static final String OWNER_SCOPE = "api";
    private static final String GLOBAL_SCOPE = "global";

    private final RateLimitCounter counter;
    private final RateLimitProperties properties;
    private final Clock clock;
    private final Counter ownerRejections;
    private final Counter globalRejections;

    public ApiRateLimiter(
            RateLimitCounter counter,
            RateLimitProperties properties,
            Clock clock,
            MeterRegistry meterRegistry) {

        this.counter = counter;
        this.properties = properties;
        this.clock = clock;
        this.ownerRejections = rejectionCounter(meterRegistry, OWNER_SCOPE);
        this.globalRejections = rejectionCounter(meterRegistry, GLOBAL_SCOPE);
    }

    /**
     * Counts one ingestion attempt for the owner and the optional global bucket.
     *
     * @throws RateLimitExceededException when either bucket exceeds its limit
     */
    public void checkIngestion(String ownerId) {
        if (!properties.enabled()) {
            return;
        }

        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        Instant windowStart = windowStart(now);
        enforce(
                "owner:" + ownerId,
                properties.requestsPerWindow(),
                OWNER_SCOPE,
                windowStart,
                now,
                ownerRejections);

        if (properties.globalRequestsPerWindow() > 0) {
            enforce(
                    "global",
                    properties.globalRequestsPerWindow(),
                    GLOBAL_SCOPE,
                    windowStart,
                    now,
                    globalRejections);
        }
    }

    private void enforce(
            String bucketKey,
            int limit,
            String scope,
            Instant windowStart,
            Instant now,
            Counter rejections) {

        RateLimitBucketRepository.BucketSnapshot snapshot =
                counter.consume(bucketKey, windowStart, now);
        if (snapshot.requestCount() <= limit) {
            return;
        }

        rejections.increment();
        // Retry-After must be at least one second; the caller may retry when the
        // aligned window rolls over.
        long retryAfterSeconds = Math.max(
                1L,
                (long) Math.ceil(Duration.between(
                        now, windowStart.plus(properties.window())).toMillis() / 1000.0));
        throw new RateLimitExceededException(retryAfterSeconds, scope);
    }

    private Instant windowStart(Instant now) {
        long windowMs = properties.window().toMillis();
        long epochMs = now.toEpochMilli();
        return Instant.ofEpochMilli(epochMs - Math.floorMod(epochMs, windowMs));
    }

    private Counter rejectionCounter(MeterRegistry meterRegistry, String scope) {
        return Counter.builder("rate.limit.rejections")
                .description("API requests rejected by the rate limiter")
                .tag("scope", scope)
                .register(meterRegistry);
    }
}
