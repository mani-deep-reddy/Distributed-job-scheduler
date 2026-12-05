package com.distributedjobscheduler.domain.model;

import com.distributedjobscheduler.domain.policy.JobRunStatus;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One execution attempt of a job.
 *
 * <p>Lease fields ({@code claimedByInstance}, {@code leaseExpiresAt}) are written
 * by workers under fenced updates; ingestion only creates the initial unstarted row.
 */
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
     * CRON ticks are created later by the scheduler, not by ingestion.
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
        // Only WAITING_DEPS/PENDING work can be cancelled. A RUNNING run is
        // in-flight and must be left for the worker/lease machinery in v1.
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
