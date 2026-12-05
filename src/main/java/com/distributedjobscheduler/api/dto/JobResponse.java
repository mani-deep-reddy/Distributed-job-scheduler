package com.distributedjobscheduler.api.dto;

import com.distributedjobscheduler.domain.policy.JobStatus;
import com.distributedjobscheduler.domain.policy.Priority;
import com.distributedjobscheduler.domain.policy.ScheduleType;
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
