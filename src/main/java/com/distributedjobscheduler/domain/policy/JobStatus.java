package com.distributedjobscheduler.domain.policy;

/**
 * Lifecycle of a job definition. Values match the {@code chk_jobs_status}
 * constraint; terminal states never transition back to ACTIVE.
 */
public enum JobStatus {
    ACTIVE,
    PAUSED,
    CANCELLED,
    COMPLETED,
    INVALID;

    public boolean isTerminal() {
        return this == CANCELLED || this == COMPLETED || this == INVALID;
    }
}
