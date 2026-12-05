package com.distributedjobscheduler.api.dto;

/**
 * Wire shape of the effective retry policy after server-side defaults are applied.
 */
public record RetryPolicyResponse(
        int maxRetries,
        long backoffBaseMs,
        long timeoutMs) {
}
