package com.distributedjobscheduler.domain.policy;

/**
 * Canonical failure codes written by the scheduler and worker execution paths.
 *
 * <p>{@code failure_code} is {@code VARCHAR(64)} in PostgreSQL; keeping the
 * values in one place prevents handler-specific strings from leaking into
 * retry/DLQ/replay classification and operator queries.
 */
public final class JobFailureCode {

    // Worker/execution outcomes.
    public static final String EXECUTION_TIMEOUT = "EXECUTION_TIMEOUT";
    public static final String INVALID_PAYLOAD = "INVALID_PAYLOAD";
    public static final String HANDLER_NOT_FOUND = "HANDLER_NOT_FOUND";
    public static final String HANDLER_FAILURE = "HANDLER_FAILURE";
    public static final String LEASE_EXPIRED = "LEASE_EXPIRED";

    // Asynchronous DAG validation and upstream propagation.
    public static final String CYCLE_DETECTED = "CYCLE_DETECTED";
    public static final String MISSING_DEPENDENCY = "MISSING_DEPENDENCY";
    public static final String INVALID_DEPENDENCY_TYPE = "INVALID_DEPENDENCY_TYPE";
    public static final String UPSTREAM_FAILED = "UPSTREAM_FAILED";
    public static final String UPSTREAM_CANCELLED = "UPSTREAM_CANCELLED";

    private JobFailureCode() {
    }
}
