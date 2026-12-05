package com.distributedjobscheduler.application;

import com.distributedjobscheduler.domain.Priority;
import com.distributedjobscheduler.domain.ScheduleType;
import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record CreateJobCommand(
        String jobType,
        JsonNode payload,
        ScheduleType scheduleType,
        Instant runAt,
        String cronExpression,
        Priority priority,
        List<UUID> dependsOn,
        Integer maxRetries,
        Long backoffBaseMs,
        Long timeoutMs) {
}
