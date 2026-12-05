package com.distributedjobscheduler.domain;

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
