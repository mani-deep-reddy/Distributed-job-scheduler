package com.distributedjobscheduler.domain;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Pure domain representation of a job definition.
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

        payload = payload.deepCopy();
    }

    public boolean isCron() {
        return scheduleType == ScheduleType.CRON;
    }

    public Job pause(Instant now) {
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
