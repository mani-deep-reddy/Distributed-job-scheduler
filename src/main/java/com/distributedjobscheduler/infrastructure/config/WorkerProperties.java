package com.distributedjobscheduler.infrastructure.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Configuration for worker polling, leases, execution capacity, and retry backoff.
 *
 * <p>The heartbeat interval must stay comfortably below the lease duration so one
 * missed heartbeat does not cause the scheduler to reclaim a healthy run.
 */
@ConfigurationProperties(prefix = "worker")
public record WorkerProperties(
        @DefaultValue("true") boolean enabled,
        String instanceId,
        @DefaultValue("250ms") Duration pollInterval,
        @DefaultValue("10") int maxConcurrentRuns,
        @DefaultValue("10") int claimBatchSize,
        @DefaultValue("30s") Duration leaseDuration,
        @DefaultValue("10s") Duration heartbeatInterval,
        @DefaultValue("20s") Duration shutdownGrace,
        @DefaultValue("30s") Duration mediumStarvationThreshold,
        @DefaultValue("60s") Duration lowStarvationThreshold,
        @DefaultValue Retry retry) {

    public WorkerProperties {
        requirePositive(pollInterval, "pollInterval");
        requirePositive(leaseDuration, "leaseDuration");
        requirePositive(heartbeatInterval, "heartbeatInterval");
        requirePositive(shutdownGrace, "shutdownGrace");
        requirePositive(mediumStarvationThreshold, "mediumStarvationThreshold");
        requirePositive(lowStarvationThreshold, "lowStarvationThreshold");
        if (maxConcurrentRuns < 1) {
            throw new IllegalArgumentException("maxConcurrentRuns must be >= 1");
        }
        if (claimBatchSize < 1) {
            throw new IllegalArgumentException("claimBatchSize must be >= 1");
        }
        if (heartbeatInterval.compareTo(leaseDuration) >= 0) {
            throw new IllegalArgumentException("heartbeatInterval must be shorter than leaseDuration");
        }
        if (retry == null) {
            throw new IllegalArgumentException("retry must not be null");
        }
    }

    /** Caps a poll batch by local execution capacity. */
    public int effectiveClaimBatchSize() {
        return Math.min(claimBatchSize, maxConcurrentRuns);
    }

    public record Retry(
            @DefaultValue("5m") Duration maxBackoff,
            @DefaultValue("0.2") double jitterRatio) {

        public Retry {
            requirePositive(maxBackoff, "maxBackoff");
            if (jitterRatio < 0 || jitterRatio > 1) {
                throw new IllegalArgumentException("jitterRatio must be between 0 and 1");
            }
        }
    }

    private static void requirePositive(Duration value, String name) {
        if (value == null || value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
    }
}
