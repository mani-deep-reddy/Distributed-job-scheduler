package com.distributedjobscheduler.application;

import com.distributedjobscheduler.domain.Priority;
import com.distributedjobscheduler.domain.RetryPolicy;
import com.distributedjobscheduler.domain.ScheduleType;
import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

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
