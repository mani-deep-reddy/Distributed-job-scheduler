package com.distributedjobscheduler.application.result;

import com.distributedjobscheduler.domain.model.JobRun;
import com.distributedjobscheduler.domain.policy.JobStatus;
import com.distributedjobscheduler.domain.policy.Priority;
import java.util.Objects;

/**
 * A run plus the job attributes needed to explain it in operator views.
 *
 * <p>Joining the job header in the same query avoids an N+1 lookup for every
 * page item and keeps owner scoping in SQL. {@code jobStatus} lets the replay
 * guard reject work whose definition was cancelled or invalidated.
 */
public record RunWithJob(
        JobRun run,
        String jobType,
        Priority priority,
        JobStatus jobStatus,
        String ownerId) {

    public RunWithJob {
        Objects.requireNonNull(run, "run must not be null");
        Objects.requireNonNull(jobType, "jobType must not be null");
        Objects.requireNonNull(priority, "priority must not be null");
        Objects.requireNonNull(jobStatus, "jobStatus must not be null");
        Objects.requireNonNull(ownerId, "ownerId must not be null");
    }
}
