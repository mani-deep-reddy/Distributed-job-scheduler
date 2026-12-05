package com.distributedjobscheduler.domain.policy;

import java.time.Duration;
import java.util.Objects;
import java.util.function.DoubleSupplier;

/**
 * Computes capped, jittered exponential retry delays.
 *
 * <p>The configured base is the HIGH-priority floor. MEDIUM and LOW multiply it
 * so lower-priority work backs off longer, reducing the chance that retry storms
 * starve fresh high-priority runs. Jitter is bounded to a configurable fraction
 * of the delay to avoid synchronized retries across workers.
 */
public final class RetryBackoffPolicy {

    // Guard the shift so a corrupt/imported attempt value cannot overflow to a
    // negative delay before the cap is applied.
    private static final int MAX_SHIFT = 30;

    private final Duration maxBackoff;
    private final double jitterRatio;
    private final DoubleSupplier jitterSource;

    public RetryBackoffPolicy(Duration maxBackoff, double jitterRatio, DoubleSupplier jitterSource) {
        Objects.requireNonNull(maxBackoff, "maxBackoff must not be null");
        if (maxBackoff.isZero() || maxBackoff.isNegative()) {
            throw new IllegalArgumentException("maxBackoff must be positive");
        }
        if (jitterRatio < 0 || jitterRatio > 1) {
            throw new IllegalArgumentException("jitterRatio must be between 0 and 1");
        }
        this.maxBackoff = maxBackoff;
        this.jitterRatio = jitterRatio;
        this.jitterSource = Objects.requireNonNull(jitterSource, "jitterSource must not be null");
    }

    public Duration delay(Priority priority, int attempt, long baseBackoffMs) {
        Objects.requireNonNull(priority, "priority must not be null");
        if (attempt < 1) {
            throw new IllegalArgumentException("attempt must be >= 1");
        }
        if (baseBackoffMs < 0) {
            throw new IllegalArgumentException("baseBackoffMs must be >= 0");
        }
        if (baseBackoffMs == 0) {
            return Duration.ZERO;
        }

        double exponential = (double) baseBackoffMs
                * priorityMultiplier(priority)
                * (1L << Math.min(attempt - 1, MAX_SHIFT));
        long cappedMs = Math.min(Math.round(exponential), maxBackoff.toMillis());

        // Clamp the source defensively: a bad test/plugin supplier must not create
        // delays larger than the configured cap.
        double jitter = Math.max(0.0, Math.min(1.0, jitterSource.getAsDouble()));
        long jitteredMs = cappedMs + Math.round(cappedMs * jitterRatio * jitter);
        return Duration.ofMillis(Math.min(jitteredMs, maxBackoff.toMillis()));
    }

    private double priorityMultiplier(Priority priority) {
        return switch (priority) {
            case HIGH -> 1.0;
            case MEDIUM -> 2.0;
            case LOW -> 4.0;
        };
    }
}
