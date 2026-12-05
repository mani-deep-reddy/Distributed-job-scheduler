package com.distributedjobscheduler.application.exception;

import java.util.UUID;

public class JobNotFoundException extends RuntimeException {

    private final UUID jobId;

    public JobNotFoundException(UUID jobId) {
        super("Job " + jobId + " was not found");
        this.jobId = jobId;
    }

    public UUID jobId() {
        return jobId;
    }
}
