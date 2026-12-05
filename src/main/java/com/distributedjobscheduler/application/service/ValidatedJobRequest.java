package com.distributedjobscheduler.application.service;

import com.distributedjobscheduler.domain.policy.Priority;
import com.distributedjobscheduler.domain.policy.RetryPolicy;
import com.distributedjobscheduler.domain.policy.ScheduleType;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Normalized, validated ingestion request.
 *
 * <p>Defaults and schedule-field exclusivity have already been applied, so services
 * can consume these values without re-checking raw nullable DTO fields.
 */
record ValidatedJobRequest(
        String jobType,
        JsonNode payload,
        ScheduleType scheduleType,
        Instant scheduledFor,
        String cronExpression,
        Priority priority,
        RetryPolicy retryPolicy,
        List<UUID> dependsOn) {
}
