package com.distributedjobscheduler.infrastructure.persistence;

import com.distributedjobscheduler.domain.model.CronSchedule;
import com.distributedjobscheduler.domain.model.Job;
import com.distributedjobscheduler.domain.model.JobHeader;
import com.distributedjobscheduler.domain.policy.JobStatus;
import com.distributedjobscheduler.domain.policy.ScheduleType;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Native JDBC repository for job definitions.
 *
 * <p>SQL is explicit because idempotency and pagination rely on PostgreSQL
 * primitives (transaction advisory locks, row-value keyset comparison) that are
 * clearer here than through derived queries.
 */
@Repository
public class JobRepository {

    private static final String JOB_COLUMNS = """
            id, owner_id, idempotency_key, job_type, payload, schedule_type, scheduled_for,
            cron_expression, priority, max_retries, backoff_base_ms, timeout_ms, status,
            failure_code, failure_reason, created_at, updated_at
            """;

    private final NamedParameterJdbcTemplate jdbc;
    private final JobRowMapper rowMapper;

    public JobRepository(NamedParameterJdbcTemplate jdbc, JobRowMapper rowMapper) {
        this.jdbc = jdbc;
        this.rowMapper = rowMapper;
    }

    public void insert(Job job) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("id", job.id())
                .addValue("ownerId", job.ownerId())
                .addValue("idempotencyKey", job.idempotencyKey())
                .addValue("jobType", job.jobType())
                .addValue("payload", job.payload().toString())
                .addValue("scheduleType", job.scheduleType().name())
                .addValue("scheduledFor", SqlTime.toOffsetDateTime(job.scheduledFor()))
                .addValue("cronExpression", job.cronExpression())
                .addValue("priority", job.priority().name())
                .addValue("maxRetries", job.retryPolicy().maxRetries())
                .addValue("backoffBaseMs", job.retryPolicy().backoffBaseMs())
                .addValue("timeoutMs", job.retryPolicy().timeoutMs())
                .addValue("status", job.status().name())
                .addValue("failureCode", job.failureCode())
                .addValue("failureReason", job.failureReason())
                .addValue("createdAt", SqlTime.toOffsetDateTime(job.createdAt()))
                .addValue("updatedAt", SqlTime.toOffsetDateTime(job.updatedAt()));

        jdbc.update("""
                INSERT INTO jobs (
                    id, owner_id, idempotency_key, job_type, payload, schedule_type, scheduled_for,
                    cron_expression, priority, max_retries, backoff_base_ms, timeout_ms, status,
                    failure_code, failure_reason, created_at, updated_at
                ) VALUES (
                    :id, :ownerId, :idempotencyKey, :jobType, CAST(:payload AS jsonb), :scheduleType,
                    :scheduledFor, :cronExpression, :priority, :maxRetries, :backoffBaseMs,
                    :timeoutMs, :status, :failureCode, :failureReason, :createdAt, :updatedAt
                )
                """, params);
    }

    public Optional<Job> findById(UUID id) {
        return jdbc.query(
                        "SELECT " + JOB_COLUMNS + " FROM jobs WHERE id = :id",
                        new MapSqlParameterSource("id", id),
                        rowMapper)
                .stream()
                .findFirst();
    }

    public Optional<Job> findByIdAndOwner(UUID id, String ownerId) {
        return jdbc.query(
                        "SELECT " + JOB_COLUMNS
                                + " FROM jobs WHERE id = :id AND owner_id = :ownerId",
                        new MapSqlParameterSource()
                                .addValue("id", id)
                                .addValue("ownerId", ownerId),
                        rowMapper)
                .stream()
                .findFirst();
    }

    public Optional<Job> findByOwnerAndIdempotencyKey(String ownerId, String idempotencyKey) {
        return jdbc.query(
                        "SELECT " + JOB_COLUMNS
                                + " FROM jobs WHERE owner_id = :ownerId AND idempotency_key = :idempotencyKey",
                        new MapSqlParameterSource()
                                .addValue("ownerId", ownerId)
                                .addValue("idempotencyKey", idempotencyKey),
                        rowMapper)
                .stream()
                .findFirst();
    }

    /**
     * Transaction-scoped PostgreSQL advisory lock. A false result means another
     * request for the same (owner, idempotency key) is currently in flight.
     *
     * <p>The lock is released automatically at commit/rollback, so it cannot be
     * leaked by a request that fails after acquiring it.
     */
    public boolean tryAcquireIdempotencyLock(String lockKey) {
        Boolean acquired = jdbc.queryForObject(
                "SELECT pg_try_advisory_xact_lock(hashtextextended(:lockKey, 0))",
                new MapSqlParameterSource("lockKey", lockKey),
                Boolean.class);
        return Boolean.TRUE.equals(acquired);
    }

    public List<Job> findPage(
            String ownerId,
            Instant cursorCreatedAt,
            UUID cursorId,
            int limit) {

        StringBuilder sql = new StringBuilder("SELECT " + JOB_COLUMNS + " FROM jobs WHERE 1 = 1");
        MapSqlParameterSource params = new MapSqlParameterSource().addValue("limit", limit);

        // Owner filtering stays in SQL so admin/non-admin listing share one query.
        if (ownerId != null) {
            sql.append(" AND owner_id = :ownerId");
            params.addValue("ownerId", ownerId);
        }
        // Row-value comparison is the keyset cursor: strictly older (created_at, id)
        // pairs, using the id as tie-breaker for jobs created in the same microsecond.
        if (cursorCreatedAt != null) {
            sql.append(" AND (created_at, id) < (:cursorCreatedAt, :cursorId)");
            params.addValue("cursorCreatedAt", SqlTime.toOffsetDateTime(cursorCreatedAt));
            params.addValue("cursorId", cursorId);
        }

        sql.append(" ORDER BY created_at DESC, id DESC LIMIT :limit");
        return jdbc.query(sql.toString(), params, rowMapper);
    }

    public boolean updateStatus(
            UUID id,
            JobStatus expectedStatus,
            JobStatus targetStatus,
            Instant updatedAt) {
        // Compare-and-set fence: callers pass the status they observed, so a
        // concurrent transition yields zero rows instead of a lost update.
        int rows = jdbc.update("""
                UPDATE jobs
                SET status = :targetStatus,
                    updated_at = :updatedAt
                WHERE id = :id
                  AND status = :expectedStatus
                """,
                new MapSqlParameterSource()
                        .addValue("id", id)
                        .addValue("expectedStatus", expectedStatus.name())
                        .addValue("targetStatus", targetStatus.name())
                        .addValue("updatedAt", SqlTime.toOffsetDateTime(updatedAt)));
        return rows == 1;
    }

    /**
     * Returns active cron definitions with the tick to resume after.
     *
     * <p>The anchor is the later of the last materialized tick and
     * {@code updated_at}. Resume updates {@code updated_at}, so a paused interval
     * is not replayed as a backlog.
     */
    public List<CronSchedule> findActiveCronSchedules() {
        return jdbc.query("""
                SELECT j.id,
                       j.cron_expression,
                       GREATEST(COALESCE(MAX(r.scheduled_for), j.updated_at), j.updated_at)
                           AS anchor_at
                FROM jobs j
                LEFT JOIN job_runs r ON r.job_id = j.id
                WHERE j.schedule_type = 'CRON'
                  AND j.status = 'ACTIVE'
                GROUP BY j.id, j.cron_expression, j.updated_at
                ORDER BY j.id
                """,
                (rs, rowNum) -> new CronSchedule(
                        rs.getObject("id", UUID.class),
                        rs.getString("cron_expression"),
                        SqlTime.toInstant(rs.getObject("anchor_at", OffsetDateTime.class))));
    }

    /** Lightweight projection for DAG validation without loading payload JSON. */
    public List<JobHeader> findAllHeaders() {
        return jdbc.query("""
                SELECT id, owner_id, schedule_type, status
                FROM jobs
                ORDER BY id
                """,
                (rs, rowNum) -> new JobHeader(
                        rs.getObject("id", UUID.class),
                        rs.getString("owner_id"),
                        ScheduleType.valueOf(rs.getString("schedule_type")),
                        JobStatus.valueOf(rs.getString("status"))));
    }

    /**
     * Marks a job definition invalid from ACTIVE only.
     *
     * <p>The expected-status predicate keeps a cancelled/completed job from being
     * overwritten by a sweep that read an older snapshot.
     */
    public boolean invalidate(
            UUID id,
            String failureCode,
            String failureReason,
            Instant updatedAt) {
        int rows = jdbc.update("""
                UPDATE jobs
                SET status = 'INVALID',
                    failure_code = :failureCode,
                    failure_reason = :failureReason,
                    updated_at = :updatedAt
                WHERE id = :id
                  AND status = 'ACTIVE'
                """,
                new MapSqlParameterSource()
                        .addValue("id", id)
                        .addValue("failureCode", failureCode)
                        .addValue("failureReason", failureReason)
                        .addValue("updatedAt", SqlTime.toOffsetDateTime(updatedAt)));
        return rows == 1;
    }
}
