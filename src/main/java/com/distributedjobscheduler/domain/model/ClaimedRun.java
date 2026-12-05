package com.distributedjobscheduler.domain.model;

import com.distributedjobscheduler.domain.policy.Priority;
import com.distributedjobscheduler.domain.policy.RetryPolicy;
import com.distributedjobscheduler.domain.policy.ScheduleType;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Objects;

/**
 * A run already owned by a worker plus the job definition needed to execute it.
 *
 * <p>The claim query joins {@code job_runs} with {@code jobs} in one statement so
 * execution never has to re-read a job that could have changed after ownership was
 * committed. The immutable payload copy keeps handler code from mutating the
 * definition seen by other attempts.
 */
public record ClaimedRun(
        JobRun run,
        String jobType,
        JsonNode payload,
        ScheduleType scheduleType,
        Priority priority,
        RetryPolicy retryPolicy) {

    public ClaimedRun {
        Objects.requireNonNull(run, "run must not be null");
        Objects.requireNonNull(jobType, "jobType must not be null");
        if (jobType.isBlank()) {
            throw new IllegalArgumentException("jobType must not be blank");
        }
        Objects.requireNonNull(payload, "payload must not be null");
        Objects.requireNonNull(scheduleType, "scheduleType must not be null");
        Objects.requireNonNull(priority, "priority must not be null");
        Objects.requireNonNull(retryPolicy, "retryPolicy must not be null");
        payload = payload.deepCopy();
    }
}
