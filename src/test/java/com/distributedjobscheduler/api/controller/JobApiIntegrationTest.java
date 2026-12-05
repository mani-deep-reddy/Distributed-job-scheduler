package com.distributedjobscheduler.api.controller;

import com.distributedjobscheduler.infrastructure.security.JwtService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class JobApiIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final Instant RUN_AT = Instant.parse("2026-06-01T12:00:00Z");
    private static final Instant FUTURE_RUN_AT = Instant.parse("2030-01-01T00:00:00Z");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    void cleanDatabase() {
        jdbc.update("DELETE FROM job_runs");
        jdbc.update("DELETE FROM job_dependencies");
        jdbc.update("DELETE FROM jobs");
    }

    @Test
    void createsOneOffJobWithPendingInitialRun() throws Exception {
        MvcResult result = mockMvc.perform(jobRequest(
                        jsonBody(oneOffPayload(RUN_AT, List.of())),
                        "key-pending",
                        "owner-create"))
                .andExpect(status().isCreated())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andReturn();

        JsonNode response = json(result);
        UUID jobId = UUID.fromString(response.get("id").asText());

        assertThat(response.get("status").asText()).isEqualTo("ACTIVE");
        assertThat(response.get("scheduleType").asText()).isEqualTo("ONE_OFF");
        assertThat(response.get("dependsOn").size()).isZero();
        assertThat(response.get("scheduledFor").asText()).isEqualTo("2026-06-01T12:00:00Z");
        assertThat(result.getResponse().getHeader(HttpHeaders.LOCATION))
                .isEqualTo("/jobs/" + jobId);

        Map<String, Object> run = jdbc.queryForMap(
                "SELECT status, scheduled_for, next_run_at FROM job_runs WHERE job_id = ?",
                jobId);
        assertThat(run.get("status")).isEqualTo("PENDING");
        assertThat(((java.sql.Timestamp) run.get("scheduled_for")).toInstant()).isEqualTo(RUN_AT);
        assertThat(((java.sql.Timestamp) run.get("next_run_at")).toInstant()).isEqualTo(RUN_AT);
    }

    @Test
    void createsWaitingDepsRunWhenDependenciesExist() throws Exception {
        UUID parentId = UUID.randomUUID();

        MvcResult result = mockMvc.perform(jobRequest(
                        jsonBody(oneOffPayload(RUN_AT, List.of(parentId))),
                        "key-deps",
                        "owner-deps"))
                .andExpect(status().isAccepted())
                .andReturn();

        JsonNode response = json(result);
        UUID jobId = UUID.fromString(response.get("id").asText());

        assertThat(response.get("dependsOn").get(0).asText()).isEqualTo(parentId.toString());

        String runStatus = jdbc.queryForObject(
                "SELECT status FROM job_runs WHERE job_id = ?", String.class, jobId);
        assertThat(runStatus).isEqualTo("WAITING_DEPS");
    }

    @Test
    void cronJobIsAcceptedWithoutInitialRun() throws Exception {
        MvcResult result = mockMvc.perform(jobRequest(
                        jsonBody(cronPayload("*/5 * * * * *", List.of())),
                        "key-cron",
                        "owner-cron"))
                .andExpect(status().isAccepted())
                .andReturn();

        JsonNode response = json(result);
        UUID jobId = UUID.fromString(response.get("id").asText());

        assertThat(response.get("scheduleType").asText()).isEqualTo("CRON");
        assertThat(response.get("scheduledFor").isNull()).isTrue();

        Integer runCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM job_runs WHERE job_id = ?", Integer.class, jobId);
        assertThat(runCount).isZero();
    }

    @Test
    void idempotentReplayReturnsStoredJobAndRejectsDifferentBody() throws Exception {
        String body = jsonBody(oneOffPayload(RUN_AT, List.of()));

        MvcResult first = mockMvc.perform(jobRequest(body, "key-idem", "owner-idem"))
                .andExpect(status().isCreated())
                .andReturn();
        UUID firstId = UUID.fromString(json(first).get("id").asText());

        MvcResult replay = mockMvc.perform(jobRequest(body, "key-idem", "owner-idem"))
                .andExpect(status().isCreated())
                .andReturn();
        UUID replayId = UUID.fromString(json(replay).get("id").asText());

        assertThat(replayId).isEqualTo(firstId);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM jobs WHERE owner_id = 'owner-idem'", Integer.class))
                .isEqualTo(1);

        String conflictingBody = jsonBody(oneOffPayload(RUN_AT, "SMS"));
        mockMvc.perform(jobRequest(conflictingBody, "key-idem", "owner-idem"))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));
    }

    @Test
    void rejectsCronJobsDeclaringDependencies() throws Exception {
        mockMvc.perform(jobRequest(
                        jsonBody(cronPayload("*/5 * * * * *", List.of(UUID.randomUUID()))),
                        "key-cron-deps",
                        "owner-validate"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("CRON_DEPENDENCY_NOT_ALLOWED"));
    }

    @Test
    void rejectsInvalidCronExpression() throws Exception {
        mockMvc.perform(jobRequest(
                        jsonBody(cronPayload("not-a-cron", List.of())),
                        "key-bad-cron",
                        "owner-validate"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_CRON_EXPRESSION"));
    }

    @Test
    void rejectsPayloadLargerThan64KiB() throws Exception {
        Map<String, Object> body = oneOffPayload(RUN_AT, List.of());
        body.put("payload", Map.of("data", "a".repeat(70_000)));

        mockMvc.perform(jobRequest(jsonBody(body), "key-oversize", "owner-validate"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));
    }

    @Test
    void rejectsNonObjectPayload() throws Exception {
        Map<String, Object> body = oneOffPayload(RUN_AT, List.of());
        body.put("payload", List.of("not", "an", "object"));

        mockMvc.perform(jobRequest(jsonBody(body), "key-schema", "owner-validate"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PAYLOAD_SCHEMA"));
    }

    @Test
    void rejectsMissingIdempotencyKey() throws Exception {
        mockMvc.perform(jobRequest(jsonBody(oneOffPayload(RUN_AT, List.of())), null, "owner-key"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("MISSING_HEADER"));
    }

    @Test
    void rejectsMissingAndInvalidJwt() throws Exception {
        mockMvc.perform(post("/jobs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Idempotency-Key", "key-no-auth")
                        .content(jsonBody(oneOffPayload(RUN_AT, List.of()))))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        mockMvc.perform(post("/jobs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Idempotency-Key", "key-bad-auth")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer not-a-real-token")
                        .content(jsonBody(oneOffPayload(RUN_AT, List.of()))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void enforcesOwnerScopeAndSupportsAdminInspection() throws Exception {
        UUID jobId = createOneOff("owner-scope", "key-scope");

        mockMvc.perform(auth(get("/jobs/" + jobId), token("owner-other")))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        mockMvc.perform(auth(get("/jobs/" + jobId), adminToken("operator")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(jobId.toString()));

        mockMvc.perform(auth(get("/jobs/" + UUID.randomUUID()), token("owner-scope")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("JOB_NOT_FOUND"));
    }

    @Test
    void cursorPaginationWalksOnlyCallerJobs() throws Exception {
        UUID first = createOneOff("owner-page", "page-1");
        UUID second = createOneOff("owner-page", "page-2");
        UUID third = createOneOff("owner-page", "page-3");
        createOneOff("owner-other-page", "page-other");

        MvcResult firstPage = mockMvc.perform(auth(get("/jobs").param("limit", "2"),
                        token("owner-page")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.hasMore").value(true))
                .andReturn();

        JsonNode pageOne = json(firstPage);
        String nextCursor = pageOne.get("nextCursor").asText();
        assertThat(nextCursor).isNotBlank();

        MvcResult secondPage = mockMvc.perform(auth(get("/jobs")
                        .param("limit", "2")
                        .param("cursor", nextCursor), token("owner-page")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.hasMore").value(false))
                .andReturn();

        JsonNode pageTwo = json(secondPage);
        assertThat(pageTwo.get("nextCursor").isNull()).isTrue();

        List<UUID> seen = new ArrayList<>();
        pageOne.get("items").forEach(item -> seen.add(UUID.fromString(item.get("id").asText())));
        pageTwo.get("items").forEach(item -> seen.add(UUID.fromString(item.get("id").asText())));

        assertThat(seen).containsExactlyInAnyOrder(first, second, third);

        mockMvc.perform(auth(get("/jobs").param("limit", "2"), token("owner-other-page")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1));
    }

    @Test
    void rejectsInvalidCursorAndOutOfRangeLimit() throws Exception {
        mockMvc.perform(auth(get("/jobs").param("cursor", "%%%"), token("owner-page")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_CURSOR"));

        mockMvc.perform(auth(get("/jobs").param("limit", "0"), token("owner-page")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_LIMIT"));
    }

    @Test
    void pausesAndResumesCronJobs() throws Exception {
        UUID cronJobId = createCron("owner-control", "key-control");

        mockMvc.perform(auth(post("/jobs/" + cronJobId + "/pause"), token("owner-control")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PAUSED"));

        mockMvc.perform(auth(post("/jobs/" + cronJobId + "/pause"), token("owner-control")))
                .andExpect(status().isConflict());

        mockMvc.perform(auth(post("/jobs/" + cronJobId + "/resume"), token("owner-control")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        mockMvc.perform(auth(post("/jobs/" + cronJobId + "/resume"), token("owner-control")))
                .andExpect(status().isConflict());

        UUID oneOffId = createOneOff("owner-control", "key-control-one-off");
        mockMvc.perform(auth(post("/jobs/" + oneOffId + "/pause"), token("owner-control")))
                .andExpect(status().isConflict());
    }

    @Test
    void triggerRequiresSatisfiedUpstreamDependencies() throws Exception {
        UUID parentId = createOneOff("owner-trigger", "trigger-parent");
        UUID dependentId = createOneOffDependingOn("owner-trigger", "trigger-dependent", parentId);

        mockMvc.perform(auth(post("/jobs/" + dependentId + "/trigger"), token("owner-trigger")))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("DEPENDENCIES_NOT_SATISFIED"))
                .andExpect(jsonPath("$.upstreamJobIds[0]").value(parentId.toString()));

        jdbc.update("""
                UPDATE job_runs
                SET status = 'SUCCEEDED', started_at = NOW(), finished_at = NOW()
                WHERE job_id = ?
                """, parentId);

        MvcResult triggered = mockMvc.perform(
                        auth(post("/jobs/" + dependentId + "/trigger"), token("owner-trigger")))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andReturn();

        UUID runId = UUID.fromString(json(triggered).get("runId").asText());
        String status = jdbc.queryForObject(
                "SELECT status FROM job_runs WHERE id = ?", String.class, runId);
        assertThat(status).isEqualTo("PENDING");
    }

    @Test
    void cancelWithoutCascadeConflictsWhenUpstreamIsUnstarted() throws Exception {
        UUID parentId = createOneOff("owner-cancel", "cancel-parent");
        UUID dependentId = createOneOffDependingOn("owner-cancel", "cancel-dependent", parentId);

        mockMvc.perform(auth(post("/jobs/" + dependentId + "/cancel"), token("owner-cancel")))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("CASCADE_REQUIRED"))
                .andExpect(jsonPath("$.upstreamJobIds[0]").value(parentId.toString()));

        assertThat(jobStatus(parentId)).isEqualTo("ACTIVE");
        assertThat(jobStatus(dependentId)).isEqualTo("ACTIVE");
    }

    @Test
    void cancelWithCascadeCancelsUnstartedUpstreamWork() throws Exception {
        UUID parentId = createOneOff("owner-cascade", "cascade-parent");
        UUID dependentId = createOneOffDependingOn("owner-cascade", "cascade-dependent", parentId);

        MvcResult result = mockMvc.perform(auth(
                        post("/jobs/" + dependentId + "/cancel").param("cascade", "true"),
                        token("owner-cascade")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andReturn();

        JsonNode response = json(result);
        List<UUID> cancelled = new ArrayList<>();
        response.get("cancelledJobIds")
                .forEach(item -> cancelled.add(UUID.fromString(item.asText())));

        assertThat(cancelled).containsExactlyInAnyOrder(parentId, dependentId);
        assertThat(response.get("alreadyRanUpstreamJobIds").size()).isZero();
        assertThat(response.get("notes").size()).isGreaterThan(0);

        assertThat(jobStatus(parentId)).isEqualTo("CANCELLED");
        assertThat(jobStatus(dependentId)).isEqualTo("CANCELLED");

        String parentRunFailure = jdbc.queryForObject(
                "SELECT failure_code FROM job_runs WHERE job_id = ?", String.class, parentId);
        assertThat(parentRunFailure).isEqualTo("UPSTREAM_CANCELLED");
    }

    @Test
    void cancelCascadeReportsAlreadyRanUpstreamJobs() throws Exception {
        UUID parentId = createOneOff("owner-already", "already-parent");
        UUID dependentId = createOneOffDependingOn("owner-already", "already-dependent", parentId);

        jdbc.update("""
                UPDATE job_runs
                SET status = 'SUCCEEDED', started_at = NOW(), finished_at = NOW()
                WHERE job_id = ?
                """, parentId);

        MvcResult result = mockMvc.perform(auth(
                        post("/jobs/" + dependentId + "/cancel").param("cascade", "true"),
                        token("owner-already")))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode response = json(result);
        assertThat(response.get("alreadyRanUpstreamJobIds").size()).isEqualTo(1);
        assertThat(response.get("alreadyRanUpstreamJobIds").get(0).asText())
                .isEqualTo(parentId.toString());

        assertThat(jobStatus(parentId)).isEqualTo("ACTIVE");
        assertThat(jobStatus(dependentId)).isEqualTo("CANCELLED");

        String parentRunStatus = jdbc.queryForObject(
                "SELECT status FROM job_runs WHERE job_id = ?", String.class, parentId);
        assertThat(parentRunStatus).isEqualTo("SUCCEEDED");
    }

    @Test
    void cancelLeavesRunningRunsUntouched() throws Exception {
        UUID jobId = createOneOff("owner-running", "running-job");
        insertRunningRun(jobId, FUTURE_RUN_AT);

        mockMvc.perform(auth(post("/jobs/" + jobId + "/cancel"), token("owner-running")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));

        assertThat(jobStatus(jobId)).isEqualTo("CANCELLED");

        List<String> statuses = jdbc.queryForList(
                "SELECT status FROM job_runs WHERE job_id = ?", String.class, jobId);
        assertThat(statuses).containsExactlyInAnyOrder("CANCELLED", "RUNNING");
    }

    private UUID createOneOff(String owner, String key) throws Exception {
        MvcResult result = mockMvc.perform(jobRequest(
                        jsonBody(oneOffPayload(RUN_AT, List.of())), key, owner))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(json(result).get("id").asText());
    }

    private UUID createOneOffDependingOn(String owner, String key, UUID parentId) throws Exception {
        MvcResult result = mockMvc.perform(jobRequest(
                        jsonBody(oneOffPayload(RUN_AT, List.of(parentId))), key, owner))
                .andExpect(status().isAccepted())
                .andReturn();
        return UUID.fromString(json(result).get("id").asText());
    }

    private UUID createCron(String owner, String key) throws Exception {
        MvcResult result = mockMvc.perform(jobRequest(
                        jsonBody(cronPayload("*/5 * * * * *", List.of())), key, owner))
                .andExpect(status().isAccepted())
                .andReturn();
        return UUID.fromString(json(result).get("id").asText());
    }

    private void insertRunningRun(UUID jobId, Instant scheduledFor) {
        OffsetDateTime scheduledAt = OffsetDateTime.ofInstant(scheduledFor, ZoneOffset.UTC);
        jdbc.update("""
                INSERT INTO job_runs (
                    id, job_id, scheduled_for, next_run_at, status, attempt,
                    claimed_by_instance, lease_expires_at, started_at
                ) VALUES (?, ?, ?, ?, 'RUNNING', 0, 'instance-1', ?, ?)
                """,
                UUID.randomUUID(),
                jobId,
                scheduledAt,
                scheduledAt,
                OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(45),
                OffsetDateTime.now(ZoneOffset.UTC));
    }

    private String jobStatus(UUID jobId) {
        return jdbc.queryForObject("SELECT status FROM jobs WHERE id = ?", String.class, jobId);
    }

    private MockHttpServletRequestBuilder jobRequest(String body, String key, String owner) {
        MockHttpServletRequestBuilder builder = post("/jobs")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
        if (key != null) {
            builder.header("Idempotency-Key", key);
        }
        if (owner != null) {
            builder.header(HttpHeaders.AUTHORIZATION, "Bearer " + token(owner));
        }
        return builder;
    }

    private MockHttpServletRequestBuilder auth(
            MockHttpServletRequestBuilder builder,
            String token) {
        return builder.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
    }

    private String token(String owner) {
        return jwtService.issue(owner, false);
    }

    private String adminToken(String owner) {
        return jwtService.issue(owner, true);
    }

    private Map<String, Object> oneOffPayload(Instant runAt, List<UUID> dependsOn) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("jobType", "EMAIL");
        body.put("payload", Map.of("recipient", "user@example.com"));
        body.put("scheduleType", "ONE_OFF");
        body.put("runAt", runAt.toString());
        body.put("priority", "MEDIUM");
        body.put("dependsOn", dependsOn);
        return body;
    }

    private Map<String, Object> oneOffPayload(Instant runAt, String jobType) {
        Map<String, Object> body = oneOffPayload(runAt, List.of());
        body.put("jobType", jobType);
        return body;
    }

    private Map<String, Object> cronPayload(String expression, List<UUID> dependsOn) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("jobType", "REPORT");
        body.put("payload", Map.of("scope", "daily"));
        body.put("scheduleType", "CRON");
        body.put("cronExpression", expression);
        body.put("priority", "MEDIUM");
        body.put("dependsOn", dependsOn);
        return body;
    }

    private String jsonBody(Map<String, Object> body) {
        try {
            return objectMapper.writeValueAsString(body);
        } catch (Exception e) {
            throw new IllegalStateException("Could not serialize test request", e);
        }
    }

    private JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(
                result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }
}
