package com.distributedjobscheduler.domain.model;

import com.distributedjobscheduler.domain.policy.JobStatus;
import com.distributedjobscheduler.domain.policy.Priority;
import com.distributedjobscheduler.domain.policy.RetryPolicy;
import com.distributedjobscheduler.domain.policy.ScheduleType;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Pure domain representation of a job definition.
 *
 * <p>Instances are immutable: transition methods return a new record and reject
 * illegal jumps with {@link IllegalStateException}. Keeping the guards here means
 * the API and persistence layers share exactly one state-machine contract.
 */
public record Job(
        UUID id,
        String ownerId,
        String idempotencyKey,
        String jobType,
        JsonNode payload,
        ScheduleType scheduleType,
        Instant scheduledFor,
        String cronExpression,
        Priority priority,
        RetryPolicy retryPolicy,
        JobStatus status,
        String failureCode,
        String failureReason,
        Instant createdAt,
        Instant updatedAt) {

    public Job {
        Objects.requireNonNull(id, "id must not be null");
        requireText(ownerId, "ownerId", 128);
        requireText(idempotencyKey, "idempotencyKey", 128);
        requireText(jobType, "jobType", 64);
        Objects.requireNonNull(payload, "payload must not be null");
        Objects.requireNonNull(scheduleType, "scheduleType must not be null");
        Objects.requireNonNull(priority, "priority must not be null");
        Objects.requireNonNull(retryPolicy, "retryPolicy must not be null");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        Objects.requireNonNull(updatedAt, "updatedAt must not be null");

        // Schedule shape is mutually exclusive: a one-off needs a timestamp and
        // no cron, while a cron job needs an expression and no fixed timestamp.
        // Flyway enforces the same rule so invalid rows cannot bypass the API.
        if (scheduleType == ScheduleType.ONE_OFF) {
            if (scheduledFor == null) {
                throw new IllegalArgumentException("ONE_OFF jobs require scheduledFor");
            }
            if (cronExpression != null) {
                throw new IllegalArgumentException("ONE_OFF jobs cannot declare cronExpression");
            }
        } else {
            if (cronExpression == null || cronExpression.isBlank()) {
                throw new IllegalArgumentException("CRON jobs require cronExpression");
            }
        }

        // The payload is mutable JSON, so copy it defensively on both construction
        // and read to keep the record value-semantics safe across layers.
        payload = payload.deepCopy();
    }

    public boolean isCron() {
        return scheduleType == ScheduleType.CRON;
    }

    public Job pause(Instant now) {
        // Pausing only has meaning for recurring work; a one-off job is already
        // a single scheduled execution.
        if (!isCron()) {
            throw new IllegalStateException("Only CRON jobs can be paused");
        }
        return transition(JobStatus.ACTIVE, JobStatus.PAUSED, now, failureCode, failureReason);
    }

    public Job resume(Instant now) {
        if (!isCron()) {
            throw new IllegalStateException("Only CRON jobs can be resumed");
        }
        return transition(JobStatus.PAUSED, JobStatus.ACTIVE, now, failureCode, failureReason);
    }

    public Job cancel(Instant now) {
        // v1 never interrupts a RUNNING run. Cancellation only moves a job whose
        // run is unstarted (or a cron definition) into a terminal state.
        if (status != JobStatus.ACTIVE && status != JobStatus.PAUSED) {
            throw new IllegalStateException("Job " + id + " cannot be cancelled from " + status);
        }
        return withStatus(JobStatus.CANCELLED, now, failureCode, failureReason);
    }

    public Job complete(Instant now) {
        return transition(JobStatus.ACTIVE, JobStatus.COMPLETED, now, failureCode, failureReason);
    }

    public Job invalidate(String code, String reason, Instant now) {
        return transition(JobStatus.ACTIVE, JobStatus.INVALID, now, code, reason);
    }

    private Job transition(
            JobStatus expected,
            JobStatus target,
            Instant now,
            String nextFailureCode,
            String nextFailureReason) {
        // Callers state the legal source status they observed; this catches
        // illegal jumps and concurrent state changes before they reach SQL.
        if (status != expected) {
            throw new IllegalStateException(
                    "Job " + id + " cannot transition from " + status + " to " + target);
        }
        return withStatus(target, now, nextFailureCode, nextFailureReason);
    }

    private Job withStatus(
            JobStatus target,
            Instant now,
            String nextFailureCode,
            String nextFailureReason) {
        return new Job(
                id,
                ownerId,
                idempotencyKey,
                jobType,
                payload,
                scheduleType,
                scheduledFor,
                cronExpression,
                priority,
                retryPolicy,
                target,
                nextFailureCode,
                nextFailureReason,
                createdAt,
                now);
    }

    private static void requireText(String value, String field, int maxLength) {
        Objects.requireNonNull(value, field + " must not be null");
        if (value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        if (value.length() > maxLength) {
            throw new IllegalArgumentException(field + " must be at most " + maxLength + " characters");
        }
    }
}
