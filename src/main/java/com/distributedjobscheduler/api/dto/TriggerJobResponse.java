package com.distributedjobscheduler.api.dto;

import com.distributedjobscheduler.domain.policy.JobRunStatus;
import java.time.Instant;
import java.util.UUID;

public record TriggerJobResponse(
        UUID jobId,
        UUID runId,
        JobRunStatus status,
        Instant scheduledFor) {
}
