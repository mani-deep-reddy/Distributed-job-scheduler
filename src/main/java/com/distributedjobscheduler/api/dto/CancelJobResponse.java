package com.distributedjobscheduler.api.dto;

import com.distributedjobscheduler.domain.policy.JobStatus;
import java.util.List;
import java.util.UUID;

public record CancelJobResponse(
        UUID jobId,
        JobStatus status,
        List<UUID> cancelledJobIds,
        List<UUID> alreadyRanUpstreamJobIds,
        List<String> notes) {
}
