package com.distributedjobscheduler.domain;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record JobRun(
        UUID id,
        UUID jobId,
        Instant scheduledFor,
        Instant nextRunAt,
        JobRunStatus status,
        int attempt,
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

    public JobRun {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(jobId, "jobId must not be null");
        Objects.requireNonNull(scheduledFor, "scheduledFor must not be null");
        Objects.requireNonNull(nextRunAt, "nextRunAt must not be null");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        Objects.requireNonNull(updatedAt, "updatedAt must not be null");
        if (attempt < 0) {
            throw new IllegalArgumentException("attempt must be >= 0");
        }
        resultSummary = resultSummary == null ? null : resultSummary.deepCopy();
    }

    /**
     * ONE_OFF jobs receive an initial run immediately. Runs with parents wait for
     * scheduler-side DAG validation and upstream success before becoming PENDING.
     */
    public static JobRun initial(
            UUID id,
            UUID jobId,
            Instant scheduledFor,
            boolean hasDependencies,
            Instant now) {
        JobRunStatus status = hasDependencies ? JobRunStatus.WAITING_DEPS : JobRunStatus.PENDING;
        return new JobRun(
                id,
                jobId,
                scheduledFor,
                scheduledFor,
                status,
                0,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                true,
                now,
                now);
    }

    public JobRun cancel(String code, String reason, Instant now) {
        if (!status.isUnstarted()) {
            throw new IllegalStateException(
                    "Run " + id + " cannot be cancelled from " + status);
        }
        return new JobRun(
                id,
                jobId,
                scheduledFor,
                nextRunAt,
                JobRunStatus.CANCELLED,
                attempt,
                claimedByInstance,
                leaseExpiresAt,
                startedAt,
                finishedAt,
                durationMs,
                resultSummary,
                code,
                reason,
                false,
                createdAt,
                now);
    }
}
