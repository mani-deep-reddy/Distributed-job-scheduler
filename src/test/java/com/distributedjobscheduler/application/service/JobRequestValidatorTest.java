package com.distributedjobscheduler.application.service;

import com.distributedjobscheduler.application.command.CreateJobCommand;
import com.distributedjobscheduler.application.exception.InvalidJobRequestException;
import com.distributedjobscheduler.domain.policy.Priority;
import com.distributedjobscheduler.domain.policy.RetryPolicy;
import com.distributedjobscheduler.domain.policy.ScheduleType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JobRequestValidatorTest {

    private static final Instant NOW = Instant.parse("2026-03-01T09:30:00Z");

    private final ObjectMapper mapper = new ObjectMapper();
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final JobRequestValidator validator = new JobRequestValidator(clock, mapper);

    @Test
    void oneOffDefaultsRunAtToClock() {
        ValidatedJobRequest validated = validator.validate(command(
                ScheduleType.ONE_OFF, null, null, List.of(), payload()));

        assertThat(validated.scheduledFor()).isEqualTo(NOW);
    }

    @Test
    void oneOffKeepsCallerSuppliedRunAt() {
        Instant runAt = Instant.parse("2026-04-01T12:00:00Z");

        ValidatedJobRequest validated = validator.validate(command(
                ScheduleType.ONE_OFF, runAt, null, List.of(), payload()));

        assertThat(validated.scheduledFor()).isEqualTo(runAt);
    }

    @Test
    void appliesDefaultRetryPolicyWhenOmitted() {
        ValidatedJobRequest validated = validator.validate(new CreateJobCommand(
                "EMAIL",
                payload(),
                ScheduleType.ONE_OFF,
                NOW,
                null,
                Priority.MEDIUM,
                List.of(),
                null,
                null,
                null));

        assertThat(validated.retryPolicy()).isEqualTo(RetryPolicy.DEFAULT);
    }

    @Test
    void rejectsCronJobsWithDependencies() {
        assertThatThrownBy(() -> validator.validate(command(
                ScheduleType.CRON,
                null,
                "*/5 * * * * *",
                List.of(UUID.randomUUID()),
                payload())))
                .isInstanceOfSatisfying(InvalidJobRequestException.class,
                        ex -> assertThat(ex.code()).isEqualTo("CRON_DEPENDENCY_NOT_ALLOWED"));
    }

    @Test
    void rejectsInvalidCronExpression() {
        assertThatThrownBy(() -> validator.validate(command(
                ScheduleType.CRON, null, "not-a-cron", List.of(), payload())))
                .isInstanceOfSatisfying(InvalidJobRequestException.class,
                        ex -> assertThat(ex.code()).isEqualTo("INVALID_CRON_EXPRESSION"));
    }

    @Test
    void rejectsOneOffWithCronExpression() {
        assertThatThrownBy(() -> validator.validate(command(
                ScheduleType.ONE_OFF, NOW, "*/5 * * * * *", List.of(), payload())))
                .isInstanceOfSatisfying(InvalidJobRequestException.class,
                        ex -> assertThat(ex.code()).isEqualTo("INVALID_SCHEDULE_CONFIG"));
    }

    @Test
    void rejectsNonObjectPayload() {
        ArrayNode payload = mapper.createArrayNode().add("not-an-object");

        assertThatThrownBy(() -> validator.validate(command(
                ScheduleType.ONE_OFF, NOW, null, List.of(), payload)))
                .isInstanceOfSatisfying(InvalidJobRequestException.class,
                        ex -> assertThat(ex.code()).isEqualTo("INVALID_PAYLOAD_SCHEMA"));
    }

    @Test
    void rejectsPayloadLargerThan64KiB() {
        ObjectNode payload = mapper.createObjectNode().put("data", "a".repeat(70_000));

        assertThatThrownBy(() -> validator.validate(command(
                ScheduleType.ONE_OFF, NOW, null, List.of(), payload)))
                .isInstanceOfSatisfying(InvalidJobRequestException.class,
                        ex -> assertThat(ex.code()).isEqualTo("PAYLOAD_TOO_LARGE"));
    }

    @Test
    void rejectsDuplicateDependencies() {
        UUID dependency = UUID.randomUUID();

        assertThatThrownBy(() -> validator.validate(command(
                ScheduleType.ONE_OFF, NOW, null, List.of(dependency, dependency), payload())))
                .isInstanceOfSatisfying(InvalidJobRequestException.class,
                        ex -> assertThat(ex.code()).isEqualTo("DUPLICATE_DEPENDENCY"));
    }

    private CreateJobCommand command(
            ScheduleType scheduleType,
            Instant runAt,
            String cronExpression,
            List<UUID> dependsOn,
            JsonNode payload) {

        return new CreateJobCommand(
                "EMAIL",
                payload,
                scheduleType,
                runAt,
                cronExpression,
                Priority.MEDIUM,
                dependsOn,
                null,
                null,
                null);
    }

    private ObjectNode payload() {
        return mapper.createObjectNode().put("recipient", "user@example.com");
    }
}
