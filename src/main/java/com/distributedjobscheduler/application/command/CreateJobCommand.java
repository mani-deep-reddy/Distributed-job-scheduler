package com.distributedjobscheduler.application.command;

import com.distributedjobscheduler.domain.policy.Priority;
import com.distributedjobscheduler.domain.policy.ScheduleType;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Inbound job-ingestion command.
 *
 * <p>Nullable retry fields are resolved to defaults by the validator; keeping the
 * command free of API validation annotations lets the application layer stay
 * transport-agnostic.
 */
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
