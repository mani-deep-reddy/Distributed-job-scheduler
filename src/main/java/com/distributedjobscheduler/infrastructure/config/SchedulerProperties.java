package com.distributedjobscheduler.infrastructure.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Configuration for leader election and due-now sweeps.
 *
 * <p>Durations are bound from Spring duration strings (for example {@code 30s}).
 * The scheduler is enabled by default so a normal application start participates
 * in leader election without extra configuration.
 */
@ConfigurationProperties(prefix = "scheduler")
public record SchedulerProperties(
        @DefaultValue("true") boolean enabled,
        String instanceId,
        @DefaultValue Leader leader,
        @DefaultValue Sweep sweep) {

    public record Leader(
            @DefaultValue("30s") Duration leaseDuration,
            @DefaultValue("5s") Duration renewInterval) {

        public Leader {
            requirePositive(leaseDuration, "leaseDuration");
            requirePositive(renewInterval, "renewInterval");
        }
    }

    public record Sweep(
            @DefaultValue("1s") Duration interval,
            @DefaultValue Cron cron) {

        public Sweep {
            requirePositive(interval, "interval");
        }
    }

    public record Cron(@DefaultValue("100") int maxCatchupTicks) {

        public Cron {
            if (maxCatchupTicks < 1) {
                throw new IllegalArgumentException("maxCatchupTicks must be >= 1");
            }
        }
    }

    private static void requirePositive(Duration value, String name) {
        if (value == null || value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
    }
}
