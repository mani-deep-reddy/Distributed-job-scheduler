package com.distributedjobscheduler.domain.policy;

/**
 * How a job is triggered.
 *
 * <p>{@code ONE_OFF} executes once at {@code scheduledFor}. {@code CRON} is
 * materialized into runs by the scheduler and may not declare dependencies in v1.
 */
public enum ScheduleType {
    ONE_OFF,
    CRON
}
