package com.distributedjobscheduler.domain.policy;

/**
 * Retry budget and per-attempt timeout.
 *
 * <p>{@link #DEFAULT} keeps ingestion usable without forcing every caller to
 * restate policy values. Backoff is derived from {@code backoffBaseMs}; the
 * timeout applies to each attempt, not the whole retry chain.
 */
public record RetryPolicy(int maxRetries, long backoffBaseMs, long timeoutMs) {

    public static final RetryPolicy DEFAULT = new RetryPolicy(3, 1_000L, 30_000L);

    public RetryPolicy {
        if (maxRetries < 0) {
            throw new IllegalArgumentException("maxRetries must be >= 0");
        }
        if (backoffBaseMs < 0) {
            throw new IllegalArgumentException("backoffBaseMs must be >= 0");
        }
        if (timeoutMs <= 0) {
            throw new IllegalArgumentException("timeoutMs must be > 0");
        }
    }
}
