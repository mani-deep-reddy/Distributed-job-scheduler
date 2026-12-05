package com.distributedjobscheduler.infrastructure.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Testcontainers
class SchemaMigrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final Instant SCHEDULED_FOR = Instant.parse("2026-01-01T00:00:00Z");

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void flywayAppliesAllMigrationsInOrder() {
        List<String> versions = jdbc.queryForList(
                "SELECT version FROM flyway_schema_history WHERE success = TRUE ORDER BY installed_rank",
                String.class);

        assertThat(versions).contains("1", "2", "3", "4", "5", "6");
    }

    @Test
    void requiredTablesAndIndexesExist() {
        List<String> tables = jdbc.queryForList(
                "SELECT tablename FROM pg_tables WHERE schemaname = 'public'",
                String.class);

        assertThat(tables).contains(
                "jobs",
                "job_dependencies",
                "scheduler_leader_lease",
                "job_runs",
                "rate_limit_buckets",
                "job_run_replays");

        List<String> indexes = jdbc.queryForList(
                "SELECT indexname FROM pg_indexes WHERE schemaname = 'public'",
                String.class);

        assertThat(indexes).contains(
                "uq_jobs_owner_idempotency",
                "idx_job_deps_parent",
                "idx_jobs_owner_created",
                "uq_job_runs_job_scheduled",
                "idx_job_runs_pending_poll",
                "idx_job_runs_running_lease",
                "idx_job_runs_job_id_created",
                "idx_job_runs_retry_wait",
                "idx_job_runs_waiting_deps",
                "idx_job_runs_running_owner",
                "idx_jobs_active_cron",
                "idx_job_run_replays_run",
                "idx_job_runs_dlq",
                "idx_job_runs_job_page");
    }

    @Test
    void jobRunsExposeWorkerHeartbeatTimestamp() {
        List<String> columns = jdbc.queryForList(
                "SELECT column_name FROM information_schema.columns WHERE table_name = 'job_runs'",
                String.class);

        assertThat(columns).contains("heartbeat_at");
    }

    @Test
    void leaderLeaseIsSeededForPrimaryScheduler() {
        Map<String, Object> lease = jdbc.queryForMap(
                "SELECT leader_instance_id, fencing_token FROM scheduler_leader_lease "
                        + "WHERE lease_name = 'primary-scheduler'");

        assertThat(lease.get("leader_instance_id")).isEqualTo("__unclaimed__");
        assertThat(((Number) lease.get("fencing_token")).longValue()).isEqualTo(1L);
    }

    @Test
    void idempotencyKeyIsUniquePerOwnerOnly() {
        insertOneOffJob(UUID.randomUUID(), "owner-a", "key-1", SCHEDULED_FOR, "{}");

        assertThatThrownBy(() ->
                insertOneOffJob(UUID.randomUUID(), "owner-a", "key-1", SCHEDULED_FOR, "{}"))
                .isInstanceOf(DataIntegrityViolationException.class);

        insertOneOffJob(UUID.randomUUID(), "owner-b", "key-1", SCHEDULED_FOR, "{}");
    }

    @Test
    void dependencyParentHasNoHardForeignKey() {
        UUID jobId = UUID.randomUUID();
        insertOneOffJob(jobId, "owner-a", "orphan-parent", SCHEDULED_FOR, "{}");

        UUID missingParentId = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO job_dependencies (job_id, depends_on_job_id) VALUES (?, ?)",
                jobId,
                missingParentId);

        Integer edgeCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM job_dependencies WHERE job_id = ? AND depends_on_job_id = ?",
                Integer.class,
                jobId,
                missingParentId);
        assertThat(edgeCount).isEqualTo(1);

        Integer foreignKeyCount = jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM information_schema.table_constraints tc
                JOIN information_schema.constraint_column_usage ccu
                  ON ccu.constraint_catalog = tc.constraint_catalog
                 AND ccu.constraint_schema = tc.constraint_schema
                 AND ccu.constraint_name = tc.constraint_name
                WHERE tc.constraint_type = 'FOREIGN KEY'
                  AND tc.table_schema = 'public'
                  AND tc.table_name = 'job_dependencies'
                  AND ccu.column_name = 'depends_on_job_id'
                """, Integer.class);

        assertThat(foreignKeyCount).isZero();
    }

    @Test
    void selfDependencyIsRejected() {
        UUID jobId = UUID.randomUUID();
        insertOneOffJob(jobId, "owner-a", "self-dependency", SCHEDULED_FOR, "{}");

        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO job_dependencies (job_id, depends_on_job_id) VALUES (?, ?)",
                jobId,
                jobId))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void payloadLargerThan64KiBIsRejected() {
        String oversizedJson = "\"" + "a".repeat(65_536) + "\"";

        assertThatThrownBy(() ->
                insertOneOffJob(
                        UUID.randomUUID(),
                        "owner-a",
                        "oversized-payload",
                        SCHEDULED_FOR,
                        oversizedJson))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void scheduleConfigurationMustMatchScheduleType() {
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO jobs (
                    id, owner_id, idempotency_key, job_type, payload, schedule_type,
                    scheduled_for, cron_expression, priority, max_retries,
                    backoff_base_ms, timeout_ms, status
                ) VALUES (
                    ?, 'owner-a', 'one-off-without-time', 'TEST_JOB', '{}'::jsonb, 'ONE_OFF',
                    NULL, NULL, 'MEDIUM', 0, 0, 1000, 'ACTIVE'
                )
                """, UUID.randomUUID()))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO jobs (
                    id, owner_id, idempotency_key, job_type, payload, schedule_type,
                    scheduled_for, cron_expression, priority, max_retries,
                    backoff_base_ms, timeout_ms, status
                ) VALUES (
                    ?, 'owner-a', 'cron-without-expression', 'TEST_JOB', '{}'::jsonb, 'CRON',
                    NULL, NULL, 'MEDIUM', 0, 0, 1000, 'ACTIVE'
                )
                """, UUID.randomUUID()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void jobLevelChecksAreEnforced() {
        assertThatThrownBy(() -> insertOneOffJob(
                UUID.randomUUID(), "owner-a", "invalid-job-status", SCHEDULED_FOR, "{}",
                "MEDIUM", 0, 0L, 1000L, "BOGUS"))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThatThrownBy(() -> insertOneOffJob(
                UUID.randomUUID(), "owner-a", "invalid-priority", SCHEDULED_FOR, "{}",
                "URGENT", 0, 0L, 1000L, "ACTIVE"))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThatThrownBy(() -> insertOneOffJob(
                UUID.randomUUID(), "owner-a", "negative-retries", SCHEDULED_FOR, "{}",
                "MEDIUM", -1, 0L, 1000L, "ACTIVE"))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThatThrownBy(() -> insertOneOffJob(
                UUID.randomUUID(), "owner-a", "negative-backoff", SCHEDULED_FOR, "{}",
                "MEDIUM", 0, -1L, 1000L, "ACTIVE"))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThatThrownBy(() -> insertOneOffJob(
                UUID.randomUUID(), "owner-a", "zero-timeout", SCHEDULED_FOR, "{}",
                "MEDIUM", 0, 0L, 0L, "ACTIVE"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void jobRunUniquenessAndChecksAreEnforced() {
        UUID jobId = UUID.randomUUID();
        insertOneOffJob(jobId, "owner-a", "run-constraints", SCHEDULED_FOR, "{}");

        insertRun(UUID.randomUUID(), jobId, SCHEDULED_FOR, "PENDING", 0);

        assertThatThrownBy(() ->
                insertRun(UUID.randomUUID(), jobId, SCHEDULED_FOR, "PENDING", 0))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThatThrownBy(() ->
                insertRun(UUID.randomUUID(), jobId, SCHEDULED_FOR.plusSeconds(1), "BOGUS", 0))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThatThrownBy(() ->
                insertRun(UUID.randomUUID(), jobId, SCHEDULED_FOR.plusSeconds(2), "PENDING", -1))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void jobRunRequiresExistingJob() {
        assertThatThrownBy(() ->
                insertRun(UUID.randomUUID(), UUID.randomUUID(), SCHEDULED_FOR, "PENDING", 0))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void replayAuditIsRemovedWithItsRun() {
        UUID jobId = UUID.randomUUID();
        insertOneOffJob(jobId, "owner-a", "replay-audit", SCHEDULED_FOR, "{}");
        UUID runId = UUID.randomUUID();
        insertRun(runId, jobId, SCHEDULED_FOR, "FAILED", 2);

        jdbc.update("""
                INSERT INTO job_run_replays (
                    id, run_id, job_id, replayed_by, previous_status,
                    previous_failure_code, previous_attempt, replayed_at
                ) VALUES (?, ?, ?, 'operator', 'FAILED', 'HANDLER_FAILURE', 2, ?)
                """,
                UUID.randomUUID(),
                runId,
                jobId,
                OffsetDateTime.ofInstant(SCHEDULED_FOR, ZoneOffset.UTC));

        jdbc.update("DELETE FROM job_runs WHERE id = ?", runId);

        Integer replayCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM job_run_replays WHERE run_id = ?",
                Integer.class,
                runId);
        assertThat(replayCount).isZero();
    }

    private void insertOneOffJob(
            UUID jobId,
            String ownerId,
            String idempotencyKey,
            Instant scheduledFor,
            String payloadJson) {

        insertOneOffJob(
                jobId,
                ownerId,
                idempotencyKey,
                scheduledFor,
                payloadJson,
                "MEDIUM",
                0,
                0L,
                1000L,
                "ACTIVE");
    }

    private void insertOneOffJob(
            UUID jobId,
            String ownerId,
            String idempotencyKey,
            Instant scheduledFor,
            String payloadJson,
            String priority,
            int maxRetries,
            long backoffBaseMs,
            long timeoutMs,
            String status) {

        OffsetDateTime scheduledAt = scheduledFor == null
                ? null
                : OffsetDateTime.ofInstant(scheduledFor, ZoneOffset.UTC);

        jdbc.update("""
                INSERT INTO jobs (
                    id, owner_id, idempotency_key, job_type, payload, schedule_type,
                    scheduled_for, cron_expression, priority, max_retries,
                    backoff_base_ms, timeout_ms, status
                ) VALUES (
                    ?, ?, ?, 'TEST_JOB', CAST(? AS jsonb), 'ONE_OFF',
                    ?, NULL, ?, ?, ?, ?, ?
                )
                """,
                jobId,
                ownerId,
                idempotencyKey,
                payloadJson,
                scheduledAt,
                priority,
                maxRetries,
                backoffBaseMs,
                timeoutMs,
                status);
    }

    private void insertRun(
            UUID runId,
            UUID jobId,
            Instant scheduledFor,
            String status,
            int attempt) {

        OffsetDateTime scheduledAt = OffsetDateTime.ofInstant(scheduledFor, ZoneOffset.UTC);

        jdbc.update("""
                INSERT INTO job_runs (
                    id, job_id, scheduled_for, next_run_at, status, attempt
                ) VALUES (?, ?, ?, ?, ?, ?)
                """,
                runId,
                jobId,
                scheduledAt,
                scheduledAt,
                status,
                attempt);
    }
}
