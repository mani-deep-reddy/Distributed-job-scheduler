package com.distributedjobscheduler.application;

import com.distributedjobscheduler.domain.Priority;
import com.distributedjobscheduler.domain.RetryPolicy;
import com.distributedjobscheduler.domain.ScheduleType;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@Component
public class JobRequestValidator {

    static final int MAX_PAYLOAD_BYTES = 65_536;

    private final Clock clock;
    private final ObjectMapper objectMapper;

    public JobRequestValidator(Clock clock, ObjectMapper objectMapper) {
        this.clock = clock;
        this.objectMapper = objectMapper;
    }

    ValidatedJobRequest validate(CreateJobCommand command) {
        Objects.requireNonNull(command, "command must not be null");

        String jobType = command.jobType();
        if (jobType == null || jobType.isBlank()) {
            throw new InvalidJobRequestException("INVALID_JOB_TYPE", "jobType must not be blank");
        }
        if (jobType.length() > 64) {
            throw new InvalidJobRequestException(
                    "INVALID_JOB_TYPE", "jobType must be at most 64 characters");
        }

        JsonNode payload = command.payload();
        if (payload == null || !payload.isObject()) {
            throw new InvalidJobRequestException(
                    "INVALID_PAYLOAD_SCHEMA", "payload must be a JSON object");
        }
        validatePayloadSize(payload);

        ScheduleType scheduleType = command.scheduleType();
        if (scheduleType == null) {
            throw new InvalidJobRequestException(
                    "INVALID_SCHEDULE_TYPE", "scheduleType must not be null");
        }

        Priority priority = command.priority();
        if (priority == null) {
            throw new InvalidJobRequestException(
                    "INVALID_PRIORITY", "priority must not be null");
        }

        RetryPolicy retryPolicy = retryPolicy(command);
        List<UUID> dependsOn = dependencies(command.dependsOn());

        String cronExpression = normalizeCronExpression(command.cronExpression());

        Instant scheduledFor;
        if (scheduleType == ScheduleType.ONE_OFF) {
            if (cronExpression != null) {
                throw new InvalidJobRequestException(
                        "INVALID_SCHEDULE_CONFIG",
                        "ONE_OFF jobs must not declare cronExpression");
            }
            scheduledFor = command.runAt() == null
                    ? micros(clock.instant())
                    : micros(command.runAt());
        } else {
            if (command.runAt() != null) {
                throw new InvalidJobRequestException(
                        "INVALID_SCHEDULE_CONFIG", "CRON jobs must not declare runAt");
            }
            if (cronExpression == null) {
                throw new InvalidJobRequestException(
                        "INVALID_CRON_EXPRESSION", "CRON jobs require cronExpression");
            }
            if (!dependsOn.isEmpty()) {
                throw new InvalidJobRequestException(
                        "CRON_DEPENDENCY_NOT_ALLOWED",
                        "CRON jobs must not declare dependsOn");
            }
            validateCronExpression(cronExpression);
            scheduledFor = null;
        }

        return new ValidatedJobRequest(
                jobType,
                payload.deepCopy(),
                scheduleType,
                scheduledFor,
                cronExpression,
                priority,
                retryPolicy,
                dependsOn);
    }

    private void validatePayloadSize(JsonNode payload) {
        try {
            byte[] serialized = objectMapper.writeValueAsBytes(payload);
            if (serialized.length > MAX_PAYLOAD_BYTES) {
                throw new InvalidJobRequestException(
                        "PAYLOAD_TOO_LARGE",
                        "payload must not exceed 64 KiB");
            }
        } catch (JsonProcessingException e) {
            throw new InvalidJobRequestException(
                    "INVALID_PAYLOAD_SCHEMA", "payload could not be serialized");
        }
    }

    private RetryPolicy retryPolicy(CreateJobCommand command) {
        int maxRetries = command.maxRetries() == null
                ? RetryPolicy.DEFAULT.maxRetries()
                : command.maxRetries();
        long backoffBaseMs = command.backoffBaseMs() == null
                ? RetryPolicy.DEFAULT.backoffBaseMs()
                : command.backoffBaseMs();
        long timeoutMs = command.timeoutMs() == null
                ? RetryPolicy.DEFAULT.timeoutMs()
                : command.timeoutMs();

        if (maxRetries < 0) {
            throw new InvalidJobRequestException(
                    "INVALID_RETRY_POLICY", "maxRetries must be >= 0");
        }
        if (backoffBaseMs < 0) {
            throw new InvalidJobRequestException(
                    "INVALID_RETRY_POLICY", "backoffBaseMs must be >= 0");
        }
        if (timeoutMs <= 0) {
            throw new InvalidJobRequestException(
                    "INVALID_RETRY_POLICY", "timeoutMs must be > 0");
        }

        return new RetryPolicy(maxRetries, backoffBaseMs, timeoutMs);
    }

    private List<UUID> dependencies(List<UUID> requested) {
        if (requested == null || requested.isEmpty()) {
            return List.of();
        }
        Set<UUID> unique = new LinkedHashSet<>();
        for (UUID dependency : requested) {
            if (dependency == null) {
                throw new InvalidJobRequestException(
                        "INVALID_DEPENDENCY", "dependsOn must not contain null");
            }
            if (!unique.add(dependency)) {
                throw new InvalidJobRequestException(
                        "DUPLICATE_DEPENDENCY", "dependsOn must not contain duplicates");
            }
        }
        return new ArrayList<>(unique);
    }

    private String normalizeCronExpression(String cronExpression) {
        if (cronExpression == null || cronExpression.isBlank()) {
            return null;
        }
        return cronExpression.trim();
    }

    private void validateCronExpression(String cronExpression) {
        try {
            CronExpression.parse(cronExpression);
        } catch (IllegalArgumentException e) {
            throw new InvalidJobRequestException(
                    "INVALID_CRON_EXPRESSION", "Invalid cronExpression: " + e.getMessage());
        }
    }

    private Instant micros(Instant instant) {
        return instant.truncatedTo(ChronoUnit.MICROS);
    }
}
