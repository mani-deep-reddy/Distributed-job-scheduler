package com.distributedjobscheduler.api.dto;

import com.distributedjobscheduler.domain.Priority;
import com.distributedjobscheduler.domain.ScheduleType;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record CreateJobRequest(
        @NotBlank @Size(max = 64) String jobType,
        @NotNull JsonNode payload,
        @NotNull ScheduleType scheduleType,
        Instant runAt,
        @Size(max = 128) String cronExpression,
        @NotNull Priority priority,
        List<@NotNull UUID> dependsOn,
        @Valid RetryPolicySpec retryPolicy) {
}
