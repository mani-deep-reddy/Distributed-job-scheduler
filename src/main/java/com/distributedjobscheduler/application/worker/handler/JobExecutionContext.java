package com.distributedjobscheduler.application.worker.handler;

import com.distributedjobscheduler.application.worker.WorkerInstanceId;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Immutable metadata passed to a handler for one claimed attempt.
 */
public record JobExecutionContext(
        UUID runId,
        UUID jobId,
        WorkerInstanceId workerInstanceId,
        int attempt,
        Instant startedAt) {

    public JobExecutionContext {
        Objects.requireNonNull(runId, "runId must not be null");
        Objects.requireNonNull(jobId, "jobId must not be null");
        Objects.requireNonNull(workerInstanceId, "workerInstanceId must not be null");
        Objects.requireNonNull(startedAt, "startedAt must not be null");
        if (attempt < 1) {
            throw new IllegalArgumentException("attempt must be >= 1");
        }
    }
}
