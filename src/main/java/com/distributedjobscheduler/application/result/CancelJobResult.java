package com.distributedjobscheduler.application.result;

import com.distributedjobscheduler.domain.policy.JobStatus;
import java.util.List;
import java.util.UUID;

public record CancelJobResult(
        UUID jobId,
        JobStatus status,
        List<UUID> cancelledJobIds,
        List<UUID> alreadyRanUpstreamJobIds,
        List<String> notes) {

    public CancelJobResult {
        cancelledJobIds = List.copyOf(cancelledJobIds);
        alreadyRanUpstreamJobIds = List.copyOf(alreadyRanUpstreamJobIds);
        notes = List.copyOf(notes);
    }
}
