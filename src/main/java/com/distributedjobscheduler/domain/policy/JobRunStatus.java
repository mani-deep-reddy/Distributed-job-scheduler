package com.distributedjobscheduler.domain.policy;

/**
 * Lifecycle of a run. {@code WAITING_DEPS} and {@code PENDING} are the only
 * cancellable ("unstarted") states; v1 never cancels a RUNNING run mid-flight.
 */
public enum JobRunStatus {
    WAITING_DEPS,
    PENDING,
    RUNNING,
    RETRY_WAIT,
    SUCCEEDED,
    FAILED,
    CANCELLED;

    public boolean isUnstarted() {
        return this == WAITING_DEPS || this == PENDING;
    }

    public boolean isTerminal() {
        return this == SUCCEEDED || this == FAILED || this == CANCELLED;
    }
}
