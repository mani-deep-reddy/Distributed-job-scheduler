package com.distributedjobscheduler.application.service;

import com.distributedjobscheduler.application.command.CreateJobCommand;
import com.distributedjobscheduler.application.exception.InvalidJobRequestException;
import com.distributedjobscheduler.domain.policy.Priority;
import com.distributedjobscheduler.domain.policy.RetryPolicy;
import com.distributedjobscheduler.domain.policy.ScheduleType;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;

/**
 * Validates and normalizes raw ingestion commands before any database work.
 *
 * <p>The validator returns a {@link ValidatedJobRequest} so services never have to
 * re-interpret nullable DTO fields. Error codes are part of the API contract.
 */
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
        // Mirrors the Flyway chk_jobs_payload_size guard; checking here produces a
        // clean 400 instead of surfacing a database constraint failure.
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
        // ONE_OFF and CRON have mutually exclusive schedule fields. CRON cannot
        // join a DAG in v1, so rejecting dependsOn here keeps ingestion strict.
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
        // PostgreSQL timestamptz keeps microsecond precision; normalizing here
        // keeps in-memory responses equal to what a round-trip will read back.
        return instant.truncatedTo(ChronoUnit.MICROS);
    }
}
