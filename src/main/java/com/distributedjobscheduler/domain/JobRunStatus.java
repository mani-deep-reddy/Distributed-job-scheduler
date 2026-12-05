package com.distributedjobscheduler.domain;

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
