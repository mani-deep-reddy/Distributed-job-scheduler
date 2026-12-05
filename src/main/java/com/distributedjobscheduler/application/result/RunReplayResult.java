package com.distributedjobscheduler.application.result;

import com.distributedjobscheduler.domain.policy.JobRunStatus;
import java.time.Instant;
import java.util.UUID;

/**
 * Result of replaying a terminal DLQ run.
 *
 * <p>The prior failure/attempt fields are echoed so the operator can correlate the
 * reset run with the immutable {@code job_run_replays} audit row.
 */
public record RunReplayResult(
        UUID runId,
        UUID jobId,
        JobRunStatus status,
        int attempt,
        String previousFailureCode,
        int previousAttempt,
        Instant replayedAt) {
}
