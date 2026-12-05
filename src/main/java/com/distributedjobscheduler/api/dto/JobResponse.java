package com.distributedjobscheduler.api.dto;

import com.distributedjobscheduler.domain.JobStatus;
import com.distributedjobscheduler.domain.Priority;
import com.distributedjobscheduler.domain.ScheduleType;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record JobResponse(
        UUID id,
        JobStatus status,
        ScheduleType scheduleType,
        Instant scheduledFor,
        Priority priority,
        List<UUID> dependsOn,
        List<String> warnings) {
}
