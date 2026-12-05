package com.distributedjobscheduler.api.controller;

import com.distributedjobscheduler.infrastructure.security.JwtService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Shared PostgreSQL/MockMvc fixture for the Slice 4 API suites.
 *
 * <p>The container is started once for the JVM and reused by every subclass, even
 * when a subclass needs its own rate-limit properties/cached context.
 */
abstract class ApiIntegrationTestSupport {

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    static {
        POSTGRES.start();
    }

    static final Instant RUN_AT = Instant.parse("2026-06-01T12:00:00Z");

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected JwtService jwtService;

    @Autowired
    protected JdbcTemplate jdbc;

    @Autowired
    protected ObjectMapper objectMapper;

    @DynamicPropertySource
    static void datasourceProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @BeforeEach
    void resetApiTables() {
        // job_run_replays cascades from job_runs, but deleting explicitly keeps the
        // reset order obvious even if the FK changes later.
        jdbc.update("DELETE FROM job_run_replays");
        jdbc.update("DELETE FROM job_runs");
        jdbc.update("DELETE FROM job_dependencies");
        jdbc.update("DELETE FROM jobs");
        jdbc.update("DELETE FROM rate_limit_buckets");
    }

    protected UUID createOneOff(String owner, String idempotencyKey) throws Exception {
        MvcResult result = mockMvc.perform(jobRequest(
                        jsonBody(oneOffPayload(RUN_AT, List.of())),
                        idempotencyKey,
                        owner))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(json(result).get("id").asText());
    }

    protected UUID insertFailedRun(
            UUID jobId,
            Instant scheduledFor,
            String failureCode,
            String failureReason,
            int attempt) {

        UUID runId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO job_runs (
                    id, job_id, scheduled_for, next_run_at, status, attempt,
                    failure_code, failure_reason, retryable, finished_at, created_at, updated_at
                ) VALUES (?, ?, ?, ?, 'FAILED', ?, ?, ?, FALSE, ?, ?, ?)
                """,
                runId,
                jobId,
                ts(scheduledFor),
                ts(scheduledFor),
                attempt,
                failureCode,
                failureReason,
                ts(scheduledFor),
                ts(scheduledFor),
                ts(scheduledFor));
        return runId;
    }

    protected Map<String, Object> oneOffPayload(Instant runAt, List<UUID> dependsOn) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("jobType", "EMAIL");
        body.put("payload", Map.of("recipient", "user@example.com"));
        body.put("scheduleType", "ONE_OFF");
        body.put("runAt", runAt.toString());
        body.put("priority", "MEDIUM");
        body.put("dependsOn", dependsOn);
        return body;
    }

    protected MockHttpServletRequestBuilder jobRequest(String body, String key, String owner) {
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

    protected MockHttpServletRequestBuilder auth(
            MockHttpServletRequestBuilder builder,
            String token) {
        return builder.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
    }

    protected String token(String owner) {
        return jwtService.issue(owner, false);
    }

    protected String adminToken(String owner) {
        return jwtService.issue(owner, true);
    }

    protected String jsonBody(Map<String, Object> body) {
        try {
            return objectMapper.writeValueAsString(body);
        } catch (Exception e) {
            throw new IllegalStateException("Could not serialize test request", e);
        }
    }

    protected JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(
                result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    protected String jobStatus(UUID jobId) {
        return jdbc.queryForObject("SELECT status FROM jobs WHERE id = ?", String.class, jobId);
    }

    protected Map<String, Object> runRow(UUID runId) {
        return jdbc.queryForMap("""
                SELECT status, attempt, claimed_by_instance, lease_expires_at,
                       next_run_at, failure_code, failure_reason, retryable,
                       started_at, finished_at, result_summary
                FROM job_runs
                WHERE id = ?
                """, runId);
    }

    protected OffsetDateTime ts(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
