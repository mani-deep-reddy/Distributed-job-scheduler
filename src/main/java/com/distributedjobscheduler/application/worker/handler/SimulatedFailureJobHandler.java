package com.distributedjobscheduler.application.worker.handler;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;

/**
 * Reference handler that fails without touching external systems.
 *
 * <p>The payload may set {@code retryable=false} to exercise the terminal DLQ
 * path; the default is retryable so the backoff path is easy to test.
 */
@Component
public class SimulatedFailureJobHandler implements JobHandler<JsonNode> {

    @Override
    public String jobType() {
        return "SIMULATED_FAILURE";
    }

    @Override
    public Class<JsonNode> payloadType() {
        return JsonNode.class;
    }

    @Override
    public JobExecutionResult execute(JsonNode payload, JobExecutionContext context) {
        boolean retryable = !payload.has("retryable") || payload.path("retryable").asBoolean(true);
        return JobExecutionResult.failure(
                "SIMULATED_FAILURE",
                "Simulated handler failure",
                retryable);
    }
}
