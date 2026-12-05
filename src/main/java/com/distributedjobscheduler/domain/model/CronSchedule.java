package com.distributedjobscheduler.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Scheduling projection for an active cron job.
 *
 * <p>{@code anchorAt} is the later of the last materialized tick and the job's
 * {@code updated_at}. Pause/resume controls update {@code updated_at}, so a paused
 * interval is not replayed as a backlog of missed ticks after resume.
 */
public record CronSchedule(
        UUID jobId,
        String cronExpression,
        Instant anchorAt) {

    public CronSchedule {
        Objects.requireNonNull(jobId, "jobId must not be null");
        Objects.requireNonNull(cronExpression, "cronExpression must not be null");
        Objects.requireNonNull(anchorAt, "anchorAt must not be null");
    }
}
