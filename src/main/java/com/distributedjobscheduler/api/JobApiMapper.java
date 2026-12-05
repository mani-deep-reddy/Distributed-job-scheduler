package com.distributedjobscheduler.api;

import com.distributedjobscheduler.api.dto.CancelJobResponse;
import com.distributedjobscheduler.api.dto.CreateJobRequest;
import com.distributedjobscheduler.api.dto.JobPageResponse;
import com.distributedjobscheduler.api.dto.JobResponse;
import com.distributedjobscheduler.api.dto.TriggerJobResponse;
import com.distributedjobscheduler.application.CancelJobResult;
import com.distributedjobscheduler.application.CreateJobCommand;
import com.distributedjobscheduler.application.JobCreationResult;
import com.distributedjobscheduler.application.JobPageResult;
import com.distributedjobscheduler.application.JobWithDependencies;
import com.distributedjobscheduler.application.TriggerJobResult;
import com.distributedjobscheduler.domain.Job;
import org.springframework.stereotype.Component;

import java.util.List;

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
                job.status(),
                job.scheduleType(),
                job.scheduledFor(),
                job.priority(),
                dependsOn,
                List.of());
    }
}
