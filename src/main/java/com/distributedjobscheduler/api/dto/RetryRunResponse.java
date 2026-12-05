package com.distributedjobscheduler.api.dto;

import com.distributedjobscheduler.domain.policy.JobRunStatus;
import java.time.Instant;
import java.util.UUID;

/**
 * Result of a DLQ replay, including the prior failure/attempt for audit correlation.
 */
public record RetryRunResponse(
        UUID runId,
        UUID jobId,
        JobRunStatus status,
        int attempt,
        String previousFailureCode,
        int previousAttempt,
        Instant replayedAt) {
}
