package com.distributedjobscheduler.infrastructure.persistence;

import com.distributedjobscheduler.domain.model.ClaimedRun;
import com.distributedjobscheduler.domain.model.JobRun;
import com.distributedjobscheduler.domain.policy.Priority;
import com.distributedjobscheduler.domain.policy.RetryPolicy;
import com.distributedjobscheduler.domain.policy.ScheduleType;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Worker-specific JDBC operations on {@code job_runs}.
 *
 * <p>Claiming, lease renewal, and outcome writes all use ownership predicates so
 * two workers can never mutate the same attempt. Claims lock only run rows with
 * {@code FOR UPDATE OF r SKIP LOCKED}; the short transaction commits ownership
 * before handler code runs.
 */
@Repository
public class WorkerRunRepository {

    private static final String CLAIM_SQL = """
            WITH candidate AS (
                SELECT r.id
                FROM job_runs r
                JOIN jobs j ON j.id = r.job_id
                WHERE r.status = 'PENDING'
                  AND r.next_run_at <= :now
                  AND j.status = 'ACTIVE'
                ORDER BY
                    CASE
                        WHEN j.priority = 'HIGH' THEN 1
                        WHEN j.priority = 'MEDIUM'
                             AND r.next_run_at <= :now
                                 - make_interval(secs => CAST(:mediumStarveMs AS double precision) / 1000.0)
                            THEN 1
                        WHEN j.priority = 'LOW'
                             AND r.next_run_at <= :now
                                 - make_interval(secs => CAST(:lowStarveMs AS double precision) / 1000.0)
                            THEN 2
                        WHEN j.priority = 'MEDIUM' THEN 2
                        ELSE 3
                    END ASC,
                    r.next_run_at ASC,
                    r.id ASC
                FOR UPDATE OF r SKIP LOCKED
                LIMIT :batchSize
            )
            UPDATE job_runs r
            SET status = 'RUNNING',
                attempt = r.attempt + 1,
                claimed_by_instance = :workerId,
                lease_expires_at = :now
                    + make_interval(secs => CAST(:leaseDurationMs AS double precision) / 1000.0),
                heartbeat_at = :now,
                started_at = COALESCE(r.started_at, :now),
                updated_at = :now
            FROM candidate c, jobs j
            WHERE r.id = c.id
              AND j.id = r.job_id
            RETURNING r.id, r.job_id, r.scheduled_for, r.next_run_at, r.status, r.attempt,
                      r.claimed_by_instance, r.lease_expires_at, r.started_at, r.finished_at,
                      r.duration_ms, r.result_summary, r.failure_code, r.failure_reason,
                      r.retryable, r.created_at, r.updated_at,
                      j.job_type, j.payload, j.schedule_type, j.priority,
                      j.max_retries, j.backoff_base_ms, j.timeout_ms
            """;

    private final NamedParameterJdbcTemplate jdbc;
    private final JobRunRowMapper runRowMapper;
    private final ObjectMapper objectMapper;

    public WorkerRunRepository(
            NamedParameterJdbcTemplate jdbc,
            JobRunRowMapper runRowMapper,
            ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.runRowMapper = runRowMapper;
        this.objectMapper = objectMapper;
    }

    /**
     * Atomically claims up to {@code batchSize} due runs and returns them in
     * priority order.
     *
     * <p>The age thresholds are the starvation guard: old MEDIUM work joins the
     * HIGH tier, and old LOW work joins the MEDIUM tier. Without it, a continuous
     * stream of HIGH arrivals could postpone lower-priority work forever.
     */
    public List<ClaimedRun> claimBatch(
            String workerId,
            int batchSize,
            Duration leaseDuration,
            Instant now,
            Duration mediumStarveAfter,
            Duration lowStarveAfter) {

        if (batchSize <= 0) {
            return List.of();
        }
        return jdbc.query(
                CLAIM_SQL,
                new MapSqlParameterSource()
                        .addValue("workerId", workerId)
                        .addValue("batchSize", batchSize)
                        .addValue("leaseDurationMs", leaseDuration.toMillis())
                        .addValue("mediumStarveMs", mediumStarveAfter.toMillis())
                        .addValue("lowStarveMs", lowStarveAfter.toMillis())
                        .addValue("now", SqlTime.toOffsetDateTime(now)),
                this::mapClaimedRun);
    }

    /**
     * Extends a live lease only while this worker still owns the RUNNING attempt.
     * A zero-row result means the scheduler reclaimed the run and the local task
     * must stop.
     */
    public boolean renewLease(UUID runId, String workerId, Duration leaseDuration, Instant now) {
        int rows = jdbc.update("""
                UPDATE job_runs
                SET lease_expires_at = :now
                        + make_interval(secs => CAST(:leaseDurationMs AS double precision) / 1000.0),
                    heartbeat_at = :now,
                    updated_at = :now
                WHERE id = :runId
                  AND status = 'RUNNING'
                  AND claimed_by_instance = :workerId
                """,
                leaseParams(runId, workerId)
                        .addValue("leaseDurationMs", leaseDuration.toMillis())
                        .addValue("now", SqlTime.toOffsetDateTime(now)));
        return rows == 1;
    }

    public boolean markSucceeded(
            UUID runId,
            String workerId,
            Instant finishedAt,
            long durationMs,
            JsonNode resultSummary,
            Instant now) {

        int rows = jdbc.update("""
                UPDATE job_runs
                SET status = 'SUCCEEDED',
                    finished_at = :finishedAt,
                    duration_ms = :durationMs,
                    result_summary = CAST(:resultSummary AS jsonb),
                    failure_code = NULL,
                    failure_reason = NULL,
                    retryable = FALSE,
                    claimed_by_instance = NULL,
                    lease_expires_at = NULL,
                    heartbeat_at = NULL,
                    updated_at = :now
                WHERE id = :runId
                  AND status = 'RUNNING'
                  AND claimed_by_instance = :workerId
                """,
                ownershipParams(runId, workerId, now)
                        .addValue("finishedAt", SqlTime.toOffsetDateTime(finishedAt))
                        .addValue("durationMs", durationMs)
                        .addValue("resultSummary",
                                resultSummary == null ? null : resultSummary.toString()));
        return rows == 1;
    }

    /**
     * Schedules a retry while preserving the attempt budget. The ownership fence
     * prevents a worker whose lease was reclaimed from overwriting a newer attempt.
     */
    public boolean markRetryWait(
            UUID runId,
            String workerId,
            Instant nextRunAt,
            String failureCode,
            String failureReason,
            Instant now) {

        int rows = jdbc.update("""
                UPDATE job_runs
                SET status = 'RETRY_WAIT',
                    next_run_at = :nextRunAt,
                    finished_at = NULL,
                    duration_ms = NULL,
                    result_summary = NULL,
                    failure_code = :failureCode,
                    failure_reason = :failureReason,
                    retryable = TRUE,
                    claimed_by_instance = NULL,
                    lease_expires_at = NULL,
                    heartbeat_at = NULL,
                    updated_at = :now
                WHERE id = :runId
                  AND status = 'RUNNING'
                  AND claimed_by_instance = :workerId
                """,
                ownershipParams(runId, workerId, now)
                        .addValue("nextRunAt", SqlTime.toOffsetDateTime(nextRunAt))
                        .addValue("failureCode", failureCode)
                        .addValue("failureReason", failureReason));
        return rows == 1;
    }

    /**
     * Terminal DLQ write. {@code retryable} is explicitly false because the run
     * exhausted its budget or the failure was classified as non-retryable.
     */
    public boolean markFailed(
            UUID runId,
            String workerId,
            String failureCode,
            String failureReason,
            Instant finishedAt,
            long durationMs,
            Instant now) {

        int rows = jdbc.update("""
                UPDATE job_runs
                SET status = 'FAILED',
                    finished_at = :finishedAt,
                    duration_ms = :durationMs,
                    result_summary = NULL,
                    failure_code = :failureCode,
                    failure_reason = :failureReason,
                    retryable = FALSE,
                    claimed_by_instance = NULL,
                    lease_expires_at = NULL,
                    heartbeat_at = NULL,
                    updated_at = :now
                WHERE id = :runId
                  AND status = 'RUNNING'
                  AND claimed_by_instance = :workerId
                """,
                ownershipParams(runId, workerId, now)
                        .addValue("finishedAt", SqlTime.toOffsetDateTime(finishedAt))
                        .addValue("durationMs", durationMs)
                        .addValue("failureCode", failureCode)
                        .addValue("failureReason", failureReason));
        return rows == 1;
    }

    private MapSqlParameterSource ownershipParams(UUID runId, String workerId, Instant now) {
        return leaseParams(runId, workerId)
                .addValue("now", SqlTime.toOffsetDateTime(now));
    }

    private MapSqlParameterSource leaseParams(UUID runId, String workerId) {
        return new MapSqlParameterSource()
                .addValue("runId", runId)
                .addValue("workerId", workerId);
    }

    private ClaimedRun mapClaimedRun(ResultSet rs, int rowNum) throws SQLException {
        JobRun run = runRowMapper.mapRow(rs, rowNum);
        JsonNode payload = readPayload(rs.getString("payload"));
        RetryPolicy retryPolicy = new RetryPolicy(
                rs.getInt("max_retries"),
                rs.getLong("backoff_base_ms"),
                rs.getLong("timeout_ms"));
        return new ClaimedRun(
                run,
                rs.getString("job_type"),
                payload,
                ScheduleType.valueOf(rs.getString("schedule_type")),
                Priority.valueOf(rs.getString("priority")),
                retryPolicy);
    }

    private JsonNode readPayload(String value) {
        if (value == null) {
            return objectMapper.createObjectNode();
        }
        try {
            return objectMapper.readTree(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not read job payload JSON", e);
        }
    }
}
