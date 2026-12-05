package com.distributedjobscheduler.domain.policy;

/**
 * Canonical failure codes written by the worker/execution path.
 *
 * <p>{@code failure_code} is {@code VARCHAR(64)} in PostgreSQL; keeping the
 * values in one place prevents handler-specific strings from leaking into
 * retry/DLQ classification and operator queries.
 */
public final class JobFailureCode {

    public static final String EXECUTION_TIMEOUT = "EXECUTION_TIMEOUT";
    public static final String INVALID_PAYLOAD = "INVALID_PAYLOAD";
    public static final String HANDLER_NOT_FOUND = "HANDLER_NOT_FOUND";
    public static final String HANDLER_FAILURE = "HANDLER_FAILURE";
    public static final String LEASE_EXPIRED = "LEASE_EXPIRED";

    private JobFailureCode() {
    }
}
