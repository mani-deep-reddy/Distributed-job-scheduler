package com.distributedjobscheduler.application.worker.handler;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;

/**
 * Reference handler that returns the payload as the result summary.
 */
@Component
public class EchoJobHandler implements JobHandler<JsonNode> {

    @Override
    public String jobType() {
        return "ECHO";
    }

    @Override
    public Class<JsonNode> payloadType() {
        return JsonNode.class;
    }

    @Override
    public JobExecutionResult execute(JsonNode payload, JobExecutionContext context) {
        return JobExecutionResult.success(payload);
    }
}
