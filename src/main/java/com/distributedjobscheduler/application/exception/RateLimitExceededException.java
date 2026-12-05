package com.distributedjobscheduler.application.exception;

/**
 * Raised when an API rate limit rejects a request.
 *
 * <p>{@code retryAfterSeconds} becomes the {@code Retry-After} header; {@code scope}
 * labels the rejected bucket ({@code api} for a caller limit, {@code global} for a
 * cluster-wide limit) so metrics and ProblemDetail properties stay aligned.
 */
public class RateLimitExceededException extends RuntimeException {

    private final long retryAfterSeconds;
    private final String scope;

    public RateLimitExceededException(long retryAfterSeconds) {
        this(retryAfterSeconds, "api");
    }

    public RateLimitExceededException(long retryAfterSeconds, String scope) {
        super("Rate limit exceeded");
        this.retryAfterSeconds = Math.max(1L, retryAfterSeconds);
        this.scope = scope;
    }

    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }

    public String scope() {
        return scope;
    }
}
