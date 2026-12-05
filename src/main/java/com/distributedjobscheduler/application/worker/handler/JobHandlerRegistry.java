package com.distributedjobscheduler.application.worker.handler;

import com.distributedjobscheduler.domain.model.ClaimedRun;
import com.distributedjobscheduler.domain.policy.JobFailureCode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Routes a job type to its handler and performs typed payload conversion.
 *
 * <p>Payload conversion happens before the handler is called. A conversion
 * failure is structural and therefore non-retryable; handler exceptions are left
 * to the dispatcher, which classifies them as retryable execution failures.
 */
@Component
public class JobHandlerRegistry {

    private final Map<String, JobHandler<?>> handlersByType;
    private final ObjectMapper objectMapper;

    public JobHandlerRegistry(List<JobHandler<?>> handlers, ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        Map<String, JobHandler<?>> byType = new LinkedHashMap<>();
        for (JobHandler<?> handler : handlers) {
            JobHandler<?> previous = byType.putIfAbsent(handler.jobType(), handler);
            if (previous != null) {
                throw new IllegalStateException(
                        "Duplicate job handler for type " + handler.jobType());
            }
        }
        this.handlersByType = Map.copyOf(byType);
    }

    public Optional<JobHandler<?>> find(String jobType) {
        return Optional.ofNullable(handlersByType.get(jobType));
    }

    /**
     * Converts the payload and invokes the handler.
     *
     * @throws Exception handler failure, classified by the dispatcher
     */
    public JobExecutionResult execute(ClaimedRun run, JobExecutionContext context) throws Exception {
        JobHandler<?> handler = handlersByType.get(run.jobType());
        if (handler == null) {
            return JobExecutionResult.failure(
                    JobFailureCode.HANDLER_NOT_FOUND,
                    "No handler registered for job type " + run.jobType(),
                    false);
        }

        Object payload;
        try {
            payload = objectMapper.convertValue(run.payload(), handler.payloadType());
        } catch (IllegalArgumentException e) {
            return JobExecutionResult.failure(
                    JobFailureCode.INVALID_PAYLOAD,
                    "Payload does not match handler type " + handler.payloadType().getSimpleName(),
                    false);
        }

        return invoke(handler, payload, context);
    }

    @SuppressWarnings("unchecked")
    private JobExecutionResult invoke(
            JobHandler<?> handler,
            Object payload,
            JobExecutionContext context) throws Exception {
        JobHandler<Object> typed = (JobHandler<Object>) handler;
        return typed.execute(payload, context);
    }
}
