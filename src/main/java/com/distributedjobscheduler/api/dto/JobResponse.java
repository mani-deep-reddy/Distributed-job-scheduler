package com.distributedjobscheduler.api.dto;

import com.distributedjobscheduler.domain.policy.JobStatus;
import com.distributedjobscheduler.domain.policy.Priority;
import com.distributedjobscheduler.domain.policy.ScheduleType;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Job representation for create/get/list responses.
 *
 * <p>The full configuration is echoed so a client can reconcile its local state
 * after an idempotent replay without issuing a second GET.
 */
public record JobResponse(
        UUID id,
        String jobType,
        JsonNode payload,
        JobStatus status,
        ScheduleType scheduleType,
        Instant scheduledFor,
        String cronExpression,
        Priority priority,
        RetryPolicyResponse retryPolicy,
        List<UUID> dependsOn,
        String failureCode,
        String failureReason,
        Instant createdAt,
        Instant updatedAt,
        List<String> warnings) {
}
