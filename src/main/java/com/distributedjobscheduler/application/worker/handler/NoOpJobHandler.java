package com.distributedjobscheduler.application.worker.handler;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.springframework.stereotype.Component;

/**
 * Reference handler that completes immediately; useful for smoke tests and
 * exercising the scheduler/worker pipeline without external dependencies.
 */
@Component
public class NoOpJobHandler implements JobHandler<JsonNode> {

    @Override
    public String jobType() {
        return "NO_OP";
    }

    @Override
    public Class<JsonNode> payloadType() {
        return JsonNode.class;
    }

    @Override
    public JobExecutionResult execute(JsonNode payload, JobExecutionContext context) {
        return JobExecutionResult.success(
                JsonNodeFactory.instance.objectNode().put("status", "ok"));
    }
}
