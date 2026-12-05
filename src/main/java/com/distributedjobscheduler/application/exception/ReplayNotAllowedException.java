package com.distributedjobscheduler.application.exception;

import java.util.UUID;

/**
 * Illegal DLQ replay request (wrong state, non-retryable failure, dead job).
 *
 * <p>The {@code code} is a stable API contract value so clients can branch
 * without parsing the human-readable detail.
 */
public class ReplayNotAllowedException extends RuntimeException {

    private final UUID runId;
    private final String code;

    public ReplayNotAllowedException(UUID runId, String code, String message) {
        super(message);
        this.runId = runId;
        this.code = code;
    }

    public UUID runId() {
        return runId;
    }

    public String code() {
        return code;
    }
}
