package com.distributedjobscheduler.domain.policy;

import java.util.Set;

/**
 * Decides which terminal failures an operator may replay.
 *
 * <p>Graph and payload failures describe a broken definition, not a transient
 * execution problem; blindly re-queuing them would loop without the caller fixing
 * the underlying job. Everything else (timeouts, handler failures, lease expiry,
 * exhausted retries) is replay-eligible because the definition is still valid.
 */
public final class ReplayPolicy {

    private static final Set<String> NON_REPLAYABLE = Set.of(
            JobFailureCode.CYCLE_DETECTED,
            JobFailureCode.MISSING_DEPENDENCY,
            JobFailureCode.INVALID_DEPENDENCY_TYPE,
            JobFailureCode.UPSTREAM_FAILED,
            JobFailureCode.UPSTREAM_CANCELLED,
            JobFailureCode.INVALID_PAYLOAD);

    private ReplayPolicy() {
    }

    /**
     * An unknown/legacy code is treated as replayable so operators are never
     * blocked by metadata they cannot change; the run status/job status fences
     * still prevent unsafe transitions.
     */
    public static boolean isReplayable(String failureCode) {
        return failureCode == null || !NON_REPLAYABLE.contains(failureCode);
    }
}
