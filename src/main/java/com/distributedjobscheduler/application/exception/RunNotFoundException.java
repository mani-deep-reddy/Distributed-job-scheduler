package com.distributedjobscheduler.application.exception;

import java.util.UUID;

/**
 * Raised when a run id does not exist or is outside the caller's tenant scope.
 *
 * <p>Channeling both cases into 404 avoids leaking whether another owner's run
 * exists.
 */
public class RunNotFoundException extends RuntimeException {

    private final UUID runId;

    public RunNotFoundException(UUID runId) {
        super("Run " + runId + " was not found");
        this.runId = runId;
    }

    public UUID runId() {
        return runId;
    }
}
