package com.distributedjobscheduler.application.worker.handler;

import com.distributedjobscheduler.application.worker.WorkerInstanceId;
import com.distributedjobscheduler.domain.model.ClaimedRun;
import com.distributedjobscheduler.domain.model.JobRun;
import com.distributedjobscheduler.domain.policy.JobFailureCode;
import com.distributedjobscheduler.domain.policy.Priority;
import com.distributedjobscheduler.domain.policy.RetryPolicy;
import com.distributedjobscheduler.domain.policy.ScheduleType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JobHandlerRegistryTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void convertsPayloadAndInvokesHandler() throws Exception {
        JobHandlerRegistry registry = new JobHandlerRegistry(
                List.of(new SampleHandler()), objectMapper);
        ClaimedRun run = claimedRun("SAMPLE", objectMapper.createObjectNode().put("value", "hello"));

        JobExecutionResult result = registry.execute(run, context(run));

        assertThat(result.success()).isTrue();
        assertThat(result.resultSummary().path("echo").asText()).isEqualTo("hello");
    }

    @Test
    void invalidPayloadIsNonRetryable() throws Exception {
        JobHandlerRegistry registry = new JobHandlerRegistry(
                List.of(new SampleHandler()), objectMapper);
        ClaimedRun run = claimedRun("SAMPLE", JsonNodeFactory.instance.textNode("not-an-object"));

        JobExecutionResult result = registry.execute(run, context(run));

        assertThat(result.success()).isFalse();
        assertThat(result.failureCode()).isEqualTo(JobFailureCode.INVALID_PAYLOAD);
        assertThat(result.retryable()).isFalse();
    }

    @Test
    void unknownJobTypeIsNonRetryable() throws Exception {
        JobHandlerRegistry registry = new JobHandlerRegistry(List.of(), objectMapper);
        ClaimedRun run = claimedRun("UNKNOWN", objectMapper.createObjectNode());

        JobExecutionResult result = registry.execute(run, context(run));

        assertThat(result.failureCode()).isEqualTo(JobFailureCode.HANDLER_NOT_FOUND);
        assertThat(result.retryable()).isFalse();
    }

    @Test
    void duplicateHandlerTypesAreRejected() {
        assertThatThrownBy(() -> new JobHandlerRegistry(
                List.of(new SampleHandler(), new SampleHandler()), objectMapper))
                .isInstanceOf(IllegalStateException.class);
    }

    private ClaimedRun claimedRun(String jobType, JsonNode payload) {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        JobRun run = JobRun.initial(UUID.randomUUID(), UUID.randomUUID(), now, false, now);
        return new ClaimedRun(
                run,
                jobType,
                payload,
                ScheduleType.ONE_OFF,
                Priority.HIGH,
                RetryPolicy.DEFAULT);
    }

    private JobExecutionContext context(ClaimedRun run) {
        return new JobExecutionContext(
                run.run().id(),
                run.run().jobId(),
                new WorkerInstanceId("worker-test"),
                1,
                run.run().scheduledFor());
    }

    private record SamplePayload(String value) {
    }

    private static final class SampleHandler implements JobHandler<SamplePayload> {

        @Override
        public String jobType() {
            return "SAMPLE";
        }

        @Override
        public Class<SamplePayload> payloadType() {
            return SamplePayload.class;
        }

        @Override
        public JobExecutionResult execute(SamplePayload payload, JobExecutionContext context) {
            return JobExecutionResult.success(
                    JsonNodeFactory.instance.objectNode().put("echo", payload.value()));
        }
    }
}
