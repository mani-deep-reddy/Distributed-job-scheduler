package com.distributedjobscheduler.application.worker.handler;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Objects;

/**
 * Outcome of one handler invocation.
 *
 * <p>{@code retryable} is only meaningful for failures; the dispatcher combines
 * it with the attempt budget to choose {@code RETRY_WAIT} versus terminal
 * {@code FAILED} (DLQ).
 */
public record JobExecutionResult(
        boolean success,
        JsonNode resultSummary,
        String failureCode,
        String failureReason,
        boolean retryable) {

    public JobExecutionResult {
        if (success) {
            if (failureCode != null || failureReason != null) {
                throw new IllegalArgumentException("successful results cannot carry failure metadata");
            }
            retryable = false;
        } else {
            Objects.requireNonNull(failureCode, "failureCode must not be null for failures");
            if (failureCode.isBlank()) {
                throw new IllegalArgumentException("failureCode must not be blank");
            }
        }
        resultSummary = resultSummary == null ? null : resultSummary.deepCopy();
    }

    public static JobExecutionResult success(JsonNode resultSummary) {
        return new JobExecutionResult(true, resultSummary, null, null, false);
    }

    public static JobExecutionResult failure(String code, String reason, boolean retryable) {
        return new JobExecutionResult(false, null, code, reason, retryable);
    }
}
