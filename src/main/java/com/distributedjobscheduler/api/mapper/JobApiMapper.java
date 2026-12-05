package com.distributedjobscheduler.api.mapper;

import com.distributedjobscheduler.api.dto.CancelJobResponse;
import com.distributedjobscheduler.api.dto.CreateJobRequest;
import com.distributedjobscheduler.api.dto.JobPageResponse;
import com.distributedjobscheduler.api.dto.JobResponse;
import com.distributedjobscheduler.api.dto.RetryPolicyResponse;
import com.distributedjobscheduler.api.dto.TriggerJobResponse;
import com.distributedjobscheduler.application.command.CreateJobCommand;
import com.distributedjobscheduler.application.result.CancelJobResult;
import com.distributedjobscheduler.application.result.JobCreationResult;
import com.distributedjobscheduler.application.result.JobPageResult;
import com.distributedjobscheduler.application.result.JobWithDependencies;
import com.distributedjobscheduler.application.result.TriggerJobResult;
import com.distributedjobscheduler.domain.model.Job;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Keeps wire DTOs decoupled from domain/application records, so API shape changes
 * do not ripple into the state machine or use cases.
 */
@Component
public class JobApiMapper {

    public CreateJobCommand toCommand(CreateJobRequest request) {
        Integer maxRetries = request.retryPolicy() == null ? null : request.retryPolicy().maxRetries();
        Long backoffBaseMs = request.retryPolicy() == null ? null : request.retryPolicy().backoffBaseMs();
        Long timeoutMs = request.retryPolicy() == null ? null : request.retryPolicy().timeoutMs();
        return new CreateJobCommand(
                request.jobType(),
                request.payload(),
                request.scheduleType(),
                request.runAt(),
                request.cronExpression(),
                request.priority(),
                request.dependsOn(),
                maxRetries,
                backoffBaseMs,
                timeoutMs);
    }

    public JobResponse toResponse(JobWithDependencies value) {
        return toResponse(value.job(), value.dependsOn());
    }

    public JobResponse toResponse(JobCreationResult value) {
        return toResponse(value.job(), value.dependsOn());
    }

    public JobPageResponse toResponse(JobPageResult value) {
        List<JobResponse> items = value.items().stream()
                .map(this::toResponse)
                .toList();
        return new JobPageResponse(items, value.nextCursor(), value.hasMore());
    }

    public CancelJobResponse toResponse(CancelJobResult value) {
        return new CancelJobResponse(
                value.jobId(),
                value.status(),
                value.cancelledJobIds(),
                value.alreadyRanUpstreamJobIds(),
                value.notes());
    }

    public TriggerJobResponse toResponse(TriggerJobResult value) {
        return new TriggerJobResponse(
                value.job().id(),
                value.run().id(),
                value.run().status(),
                value.run().scheduledFor());
    }

    private JobResponse toResponse(Job job, List<java.util.UUID> dependsOn) {
        return new JobResponse(
                job.id(),
                job.jobType(),
                job.payload(),
                job.status(),
                job.scheduleType(),
                job.scheduledFor(),
                job.cronExpression(),
                job.priority(),
                new RetryPolicyResponse(
                        job.retryPolicy().maxRetries(),
                        job.retryPolicy().backoffBaseMs(),
                        job.retryPolicy().timeoutMs()),
                dependsOn,
                job.failureCode(),
                job.failureReason(),
                job.createdAt(),
                job.updatedAt(),
                List.of());
    }
}
