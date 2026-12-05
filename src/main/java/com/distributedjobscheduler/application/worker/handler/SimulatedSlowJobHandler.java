package com.distributedjobscheduler.application.worker.handler;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.springframework.stereotype.Component;

/**
 * Reference handler that sleeps so timeout and shutdown-drain behavior can be
 * exercised locally. The default sleep is intentionally longer than most test
 * timeouts; payloads can override it with {@code sleepMs}.
 */
@Component
public class SimulatedSlowJobHandler implements JobHandler<JsonNode> {

    private static final long DEFAULT_SLEEP_MS = 30_000L;

    @Override
    public String jobType() {
        return "SIMULATED_SLOW";
    }

    @Override
    public Class<JsonNode> payloadType() {
        return JsonNode.class;
    }

    @Override
    public JobExecutionResult execute(JsonNode payload, JobExecutionContext context) throws Exception {
        long sleepMs = payload.path("sleepMs").asLong(DEFAULT_SLEEP_MS);
        try {
            Thread.sleep(sleepMs);
        } catch (InterruptedException e) {
            // Preserve the interrupt so the dispatcher can distinguish a lost
            // lease/shutdown from a handler-level failure and skip the outcome write.
            Thread.currentThread().interrupt();
            throw e;
        }
        return JobExecutionResult.success(
                JsonNodeFactory.instance.objectNode().put("sleptMs", sleepMs));
    }
}
