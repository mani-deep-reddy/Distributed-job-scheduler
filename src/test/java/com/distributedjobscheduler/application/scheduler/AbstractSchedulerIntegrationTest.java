package com.distributedjobscheduler.application.scheduler;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * Shared PostgreSQL fixture for scheduler integration tests.
 *
 * <p>The production scheduling loop is disabled in test configuration; each test
 * invokes a sweep service directly so assertions do not race a background thread.
 */
@SpringBootTest
@Import(SchedulerTestClockConfig.class)
abstract class AbstractSchedulerIntegrationTest {

    // Singleton container: started once for the JVM and shared by every scheduler
    // test. A JUnit-managed @Container would stop between classes while the cached
    // Spring context kept the previous mapped port, breaking later test classes.
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    static {
        POSTGRES.start();
    }

    protected static final Instant NOW = SchedulerTestClockConfig.FIXED_NOW;

    @DynamicPropertySource
    static void datasourceProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    protected JdbcTemplate jdbc;

    @BeforeEach
    void resetDatabase() {
        jdbc.update("DELETE FROM job_runs");
        jdbc.update("DELETE FROM job_dependencies");
        jdbc.update("DELETE FROM jobs");
        jdbc.update("""
                UPDATE scheduler_leader_lease
                SET leader_instance_id = '__unclaimed__',
                    lease_expires_at = NOW() - INTERVAL '1 day',
                    fencing_token = 1,
                    updated_at = NOW()
                WHERE lease_name = 'primary-scheduler'
                """);
    }

    protected UUID insertOneOffJob(String owner, String key, Instant scheduledFor, String status) {
        return insertOneOffJob(owner, key, scheduledFor, status, 3);
    }

    protected UUID insertOneOffJob(
            String owner,
            String key,
            Instant scheduledFor,
            String status,
            int maxRetries) {

        UUID jobId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO jobs (
                    id, owner_id, idempotency_key, job_type, payload, schedule_type,
                    scheduled_for, cron_expression, priority, max_retries,
                    backoff_base_ms, timeout_ms, status, created_at, updated_at
                ) VALUES (
                    ?, ?, ?, 'TEST_JOB', '{}'::jsonb, 'ONE_OFF',
                    ?, NULL, 'MEDIUM', ?, 1000, 30000, ?, ?, ?
                )
                """,
                jobId,
                owner,
                key,
                ts(scheduledFor),
                maxRetries,
                status,
                ts(NOW),
                ts(NOW));
        return jobId;
    }

    protected UUID insertCronJob(
            String owner,
            String key,
            String cronExpression,
            String status,
            Instant createdAt,
            Instant updatedAt) {

        UUID jobId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO jobs (
                    id, owner_id, idempotency_key, job_type, payload, schedule_type,
                    scheduled_for, cron_expression, priority, max_retries,
                    backoff_base_ms, timeout_ms, status, created_at, updated_at
                ) VALUES (
                    ?, ?, ?, 'TEST_JOB', '{}'::jsonb, 'CRON',
                    NULL, ?, 'MEDIUM', 3, 1000, 30000, ?, ?, ?
                )
                """,
                jobId,
                owner,
                key,
                cronExpression,
                status,
                ts(createdAt),
                ts(updatedAt));
        return jobId;
    }

    protected UUID insertRun(UUID jobId, Instant scheduledFor, String status, int attempt) {
        return insertRun(jobId, scheduledFor, scheduledFor, status, attempt, null, null);
    }

    protected UUID insertRun(
            UUID jobId,
            Instant scheduledFor,
            String status,
            int attempt,
            String claimedBy,
            Instant leaseExpiresAt) {
        return insertRun(jobId, scheduledFor, scheduledFor, status, attempt, claimedBy, leaseExpiresAt);
    }

    protected UUID insertRun(
            UUID jobId,
            Instant scheduledFor,
            Instant nextRunAt,
            String status,
            int attempt,
            String claimedBy,
            Instant leaseExpiresAt) {

        UUID runId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO job_runs (
                    id, job_id, scheduled_for, next_run_at, status, attempt,
                    claimed_by_instance, lease_expires_at, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                runId,
                jobId,
                ts(scheduledFor),
                ts(nextRunAt),
                status,
                attempt,
                claimedBy,
                ts(leaseExpiresAt),
                ts(NOW),
                ts(NOW));
        return runId;
    }

    protected void insertDependency(UUID jobId, UUID parentId) {
        jdbc.update(
                "INSERT INTO job_dependencies (job_id, depends_on_job_id) VALUES (?, ?)",
                jobId,
                parentId);
    }

    protected String jobStatus(UUID jobId) {
        return jdbc.queryForObject("SELECT status FROM jobs WHERE id = ?", String.class, jobId);
    }

    protected String jobFailureCode(UUID jobId) {
        return jdbc.queryForObject("SELECT failure_code FROM jobs WHERE id = ?", String.class, jobId);
    }

    protected Map<String, Object> runRow(UUID runId) {
        return jdbc.queryForMap("""
                SELECT status, attempt, claimed_by_instance, lease_expires_at,
                       next_run_at, failure_code, retryable, finished_at
                FROM job_runs
                WHERE id = ?
                """, runId);
    }

    protected List<Instant> runScheduledFors(UUID jobId) {
        return jdbc.query("""
                SELECT scheduled_for
                FROM job_runs
                WHERE job_id = ?
                ORDER BY scheduled_for
                """,
                (rs, rowNum) -> rs.getObject("scheduled_for", OffsetDateTime.class).toInstant(),
                jobId);
    }

    protected OffsetDateTime ts(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
