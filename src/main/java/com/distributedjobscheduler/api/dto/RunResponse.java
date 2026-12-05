package com.distributedjobscheduler.api.dto;

import com.distributedjobscheduler.domain.policy.JobRunStatus;
import com.distributedjobscheduler.domain.policy.Priority;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.UUID;

/**
 * Operator-facing run representation used by inspection and DLQ feeds.
 *
 * <p>Lease fields are included so a heartbeat/reclaim can be correlated with the
 * owning worker without exposing the raw database row.
 */
public record RunResponse(
        UUID runId,
        UUID jobId,
        String jobType,
        Priority priority,
        JobRunStatus status,
        int attempt,
        Instant scheduledFor,
        Instant nextRunAt,
        String claimedByInstance,
        Instant leaseExpiresAt,
        Instant startedAt,
        Instant finishedAt,
        Long durationMs,
        JsonNode resultSummary,
        String failureCode,
        String failureReason,
        boolean retryable,
        Instant createdAt,
        Instant updatedAt) {
}
