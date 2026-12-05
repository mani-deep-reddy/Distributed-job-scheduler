package com.distributedjobscheduler.api.mapper;

import com.distributedjobscheduler.api.dto.RetryRunResponse;
import com.distributedjobscheduler.api.dto.RunPageResponse;
import com.distributedjobscheduler.api.dto.RunResponse;
import com.distributedjobscheduler.application.result.RunPageResult;
import com.distributedjobscheduler.application.result.RunReplayResult;
import com.distributedjobscheduler.application.result.RunWithJob;
import com.distributedjobscheduler.domain.model.JobRun;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Maps run projections and replay results into wire DTOs.
 */
@Component
public class RunApiMapper {

    public RunResponse toResponse(RunWithJob value) {
        JobRun run = value.run();
        return new RunResponse(
                run.id(),
                run.jobId(),
                value.jobType(),
                value.priority(),
                run.status(),
                run.attempt(),
                run.scheduledFor(),
                run.nextRunAt(),
                run.claimedByInstance(),
                run.leaseExpiresAt(),
                run.startedAt(),
                run.finishedAt(),
                run.durationMs(),
                run.resultSummary(),
                run.failureCode(),
                run.failureReason(),
                run.retryable(),
                run.createdAt(),
                run.updatedAt());
    }

    public RunPageResponse toResponse(RunPageResult value) {
        List<RunResponse> items = value.items().stream()
                .map(this::toResponse)
                .toList();
        return new RunPageResponse(items, value.nextCursor(), value.hasMore());
    }

    public RetryRunResponse toResponse(RunReplayResult value) {
        return new RetryRunResponse(
                value.runId(),
                value.jobId(),
                value.status(),
                value.attempt(),
                value.previousFailureCode(),
                value.previousAttempt(),
                value.replayedAt());
    }
}
