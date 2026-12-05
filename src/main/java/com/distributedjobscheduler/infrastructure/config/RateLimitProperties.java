package com.distributedjobscheduler.infrastructure.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * API ingestion rate-limit configuration.
 *
 * <p>Limits are fixed windows per owner and optionally cluster-wide. A global limit
 * of {@code 0} disables that second check; per-owner limiting stays available so one
 * noisy tenant cannot consume the whole ingestion budget.
 */
@ConfigurationProperties(prefix = "api.rate-limit")
public record RateLimitProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("120") int requestsPerWindow,
        @DefaultValue("1m") Duration window,
        @DefaultValue("0") int globalRequestsPerWindow) {

    public RateLimitProperties {
        if (window == null || window.isZero() || window.isNegative()) {
            throw new IllegalArgumentException("window must be positive");
        }
        if (requestsPerWindow < 1) {
            throw new IllegalArgumentException("requestsPerWindow must be >= 1");
        }
        if (globalRequestsPerWindow < 0) {
            throw new IllegalArgumentException("globalRequestsPerWindow must be >= 0");
        }
    }
}
