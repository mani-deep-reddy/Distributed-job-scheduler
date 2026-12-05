package com.distributedjobscheduler.application.worker;

import com.distributedjobscheduler.domain.model.ClaimedRun;
import com.distributedjobscheduler.domain.model.Job;
import com.distributedjobscheduler.domain.model.JobRun;
import com.distributedjobscheduler.infrastructure.persistence.JobRepository;
import com.distributedjobscheduler.infrastructure.persistence.JobRunRepository;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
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
 * Shared PostgreSQL fixture for worker integration tests.
 *
 * <p>The production polling loop is disabled in test configuration; each test
 * claims/executes explicitly so assertions do not race a background thread.
 */
@SpringBootTest
@Import(WorkerTestClockConfig.class)
abstract class AbstractWorkerIntegrationTest {

    // Singleton container: one PostgreSQL instance for the whole worker test
    // class hierarchy avoids the cached-context/stopped-port problem.
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    static {
        POSTGRES.start();
    }

    protected static final Instant NOW = WorkerTestClockConfig.FIXED_NOW;

    @DynamicPropertySource
    static void datasourceProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    protected JdbcTemplate jdbc;

    @Autowired
    protected JobRunRepository jobRunRepository;

    @Autowired
    protected JobRepository jobRepository;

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

    protected UUID insertOneOffJob(
            String jobType,
            String payloadJson,
            String priority,
            int maxRetries,
            long backoffBaseMs,
            long timeoutMs,
            String status) {

        UUID jobId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO jobs (
                    id, owner_id, idempotency_key, job_type, payload, schedule_type,
                    scheduled_for, cron_expression, priority, max_retries,
                    backoff_base_ms, timeout_ms, status, created_at, updated_at
                ) VALUES (
                    ?, 'worker-test', ?, ?, CAST(? AS jsonb), 'ONE_OFF',
                    ?, NULL, ?, ?, ?, ?, ?, ?, ?
                )
                """,
                jobId,
                UUID.randomUUID().toString(),
                jobType,
                payloadJson,
                ts(NOW.minusSeconds(300)),
                priority,
                maxRetries,
                backoffBaseMs,
                timeoutMs,
                status,
                ts(NOW),
                ts(NOW));
        return jobId;
    }

    protected UUID insertPendingRun(UUID jobId, Instant nextRunAt) {
        return insertRun(
                jobId,
                nextRunAt,
                nextRunAt,
                "PENDING",
                0,
                null,
                null,
                null);
    }

    protected UUID insertRunningRun(
            UUID jobId,
            int attempt,
            String claimedBy,
            Instant startedAt,
            Instant leaseExpiresAt) {
        return insertRun(
                jobId,
                NOW.minusSeconds(300),
                NOW.minusSeconds(300),
                "RUNNING",
                attempt,
                claimedBy,
                leaseExpiresAt,
                startedAt);
    }

    protected UUID insertRun(
            UUID jobId,
            Instant scheduledFor,
            Instant nextRunAt,
            String status,
            int attempt,
            String claimedBy,
            Instant leaseExpiresAt,
            Instant startedAt) {

        UUID runId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO job_runs (
                    id, job_id, scheduled_for, next_run_at, status, attempt,
                    claimed_by_instance, lease_expires_at, heartbeat_at,
                    started_at, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                runId,
                jobId,
                ts(scheduledFor),
                ts(nextRunAt),
                status,
                attempt,
                claimedBy,
                ts(leaseExpiresAt),
                claimedBy == null ? null : ts(NOW),
                ts(startedAt),
                ts(NOW),
                ts(NOW));
        return runId;
    }

    protected ClaimedRun claimedRun(UUID runId) {
        JobRun run = jobRunRepository.findById(runId).orElseThrow();
        Job job = jobRepository.findById(run.jobId()).orElseThrow();
        return new ClaimedRun(
                run,
                job.jobType(),
                job.payload(),
                job.scheduleType(),
                job.priority(),
                job.retryPolicy());
    }

    protected Map<String, Object> runRow(UUID runId) {
        return jdbc.queryForMap("""
                SELECT status, attempt, claimed_by_instance, lease_expires_at, heartbeat_at,
                       next_run_at, failure_code, failure_reason, retryable,
                       finished_at, duration_ms, result_summary
                FROM job_runs
                WHERE id = ?
                """, runId);
    }

    protected String jobStatus(UUID jobId) {
        return jdbc.queryForObject("SELECT status FROM jobs WHERE id = ?", String.class, jobId);
    }

    protected OffsetDateTime ts(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
