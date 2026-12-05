package com.distributedjobscheduler.infrastructure.persistence;

import com.distributedjobscheduler.application.result.RunWithJob;
import com.distributedjobscheduler.application.support.RunCursor;
import com.distributedjobscheduler.domain.model.JobRun;
import com.distributedjobscheduler.domain.policy.JobRunStatus;
import com.distributedjobscheduler.domain.policy.JobStatus;
import com.distributedjobscheduler.domain.policy.Priority;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Read/replay queries for run inspection, DLQ feeds, and queue-depth metrics.
 *
 * <p>Pagination is keyset-based on {@code (created_at DESC, id DESC)}: the row-value
 * comparison lets PostgreSQL use the partial DLQ / per-job indexes instead of
 * rescanning earlier pages as OFFSET would.
 */
@Repository
public class RunInspectionRepository {

    private static final String RUN_WITH_JOB_COLUMNS = """
            r.id, r.job_id, r.scheduled_for, r.next_run_at, r.status, r.attempt,
            r.claimed_by_instance, r.lease_expires_at, r.started_at, r.finished_at,
            r.duration_ms, r.result_summary, r.failure_code, r.failure_reason,
            r.retryable, r.created_at, r.updated_at,
            j.job_type, j.priority, j.status AS job_status, j.owner_id
            """;

    private final NamedParameterJdbcTemplate jdbc;
    private final JobRunRowMapper runRowMapper;
    private final RowMapper<RunWithJob> joinedRowMapper = this::mapJoinedRow;

    public RunInspectionRepository(
            NamedParameterJdbcTemplate jdbc,
            JobRunRowMapper runRowMapper) {
        this.jdbc = jdbc;
        this.runRowMapper = runRowMapper;
    }

    public Optional<RunWithJob> findById(UUID runId) {
        return jdbc.query(
                        "SELECT " + RUN_WITH_JOB_COLUMNS
                                + " FROM job_runs r JOIN jobs j ON j.id = r.job_id"
                                + " WHERE r.id = :runId",
                        new MapSqlParameterSource("runId", runId),
                        joinedRowMapper)
                .stream()
                .findFirst();
    }

    /**
     * One page of runs for a job. The optional status filter backs
     * {@code GET /jobs/{id}/runs?status=FAILED}, which is the per-job DLQ view.
     */
    public List<RunWithJob> findRunsPage(
            UUID jobId,
            JobRunStatus status,
            RunCursor cursor,
            int limit) {

        StringBuilder sql = new StringBuilder("SELECT " + RUN_WITH_JOB_COLUMNS
                + " FROM job_runs r JOIN jobs j ON j.id = r.job_id"
                + " WHERE r.job_id = :jobId");
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("jobId", jobId)
                .addValue("limit", limit);

        if (status != null) {
            sql.append(" AND r.status = :status");
            params.addValue("status", status.name());
        }
        appendKeyset(sql, params, cursor);
        sql.append(" ORDER BY r.created_at DESC, r.id DESC LIMIT :limit");
        return jdbc.query(sql.toString(), params, joinedRowMapper);
    }

    /**
     * DLQ feed: terminal FAILED runs, newest first. {@code ownerId} is null only
     * for admin callers, so tenant scoping is never applied in memory.
     */
    public List<RunWithJob> findDlqPage(
            String ownerId,
            RunCursor cursor,
            int limit) {

        StringBuilder sql = new StringBuilder("SELECT " + RUN_WITH_JOB_COLUMNS
                + " FROM job_runs r JOIN jobs j ON j.id = r.job_id"
                + " WHERE r.status = 'FAILED'");
        MapSqlParameterSource params = new MapSqlParameterSource().addValue("limit", limit);

        if (ownerId != null) {
            sql.append(" AND j.owner_id = :ownerId");
            params.addValue("ownerId", ownerId);
        }
        appendKeyset(sql, params, cursor);
        sql.append(" ORDER BY r.created_at DESC, r.id DESC LIMIT :limit");
        return jdbc.query(sql.toString(), params, joinedRowMapper);
    }

    /**
     * Resets a FAILED run for replay under a status fence so only one concurrent
     * replay can win; the attempt budget restarts at zero and every lease/result
     * field is cleared to avoid inheriting the prior attempt.
     *
     * @return {@code true} when this caller transitioned the run
     */
    public boolean replayFailedRun(UUID runId, Instant now) {
        int rows = jdbc.update("""
                UPDATE job_runs
                SET status = 'PENDING',
                    attempt = 0,
                    next_run_at = :now,
                    claimed_by_instance = NULL,
                    lease_expires_at = NULL,
                    heartbeat_at = NULL,
                    started_at = NULL,
                    finished_at = NULL,
                    duration_ms = NULL,
                    result_summary = NULL,
                    failure_code = NULL,
                    failure_reason = NULL,
                    retryable = TRUE,
                    updated_at = :now
                WHERE id = :runId
                  AND status = 'FAILED'
                """,
                new MapSqlParameterSource()
                        .addValue("runId", runId)
                        .addValue("now", SqlTime.toOffsetDateTime(now)));
        return rows == 1;
    }

    public void insertReplayAudit(
            UUID replayId,
            UUID runId,
            UUID jobId,
            String replayedBy,
            JobRunStatus previousStatus,
            String previousFailureCode,
            int previousAttempt,
            Instant replayedAt) {

        jdbc.update("""
                INSERT INTO job_run_replays (
                    id, run_id, job_id, replayed_by, previous_status,
                    previous_failure_code, previous_attempt, replayed_at
                ) VALUES (
                    :id, :runId, :jobId, :replayedBy, :previousStatus,
                    :previousFailureCode, :previousAttempt, :replayedAt
                )
                """,
                new MapSqlParameterSource()
                        .addValue("id", replayId)
                        .addValue("runId", runId)
                        .addValue("jobId", jobId)
                        .addValue("replayedBy", replayedBy)
                        .addValue("previousStatus", previousStatus.name())
                        .addValue("previousFailureCode", previousFailureCode)
                        .addValue("previousAttempt", previousAttempt)
                        .addValue("replayedAt", SqlTime.toOffsetDateTime(replayedAt)));
    }

    /**
     * Pending queue depth and oldest wait per priority. The age is clamped at zero
     * because scheduled-for-the-future runs would otherwise report negative wait.
     */
    public List<PendingQueueSnapshot> pendingQueueSnapshot(Instant now) {
        return jdbc.query("""
                SELECT j.priority,
                       COUNT(*) AS pending_count,
                       COALESCE(GREATEST(
                           EXTRACT(EPOCH FROM (CAST(:now AS timestamptz) - MIN(r.next_run_at))),
                           0), 0) AS oldest_age_seconds
                FROM job_runs r
                JOIN jobs j ON j.id = r.job_id
                WHERE r.status = 'PENDING'
                  AND j.status = 'ACTIVE'
                GROUP BY j.priority
                """,
                new MapSqlParameterSource("now", SqlTime.toOffsetDateTime(now)),
                (rs, rowNum) -> new PendingQueueSnapshot(
                        Priority.valueOf(rs.getString("priority")),
                        rs.getLong("pending_count"),
                        rs.getDouble("oldest_age_seconds")));
    }

    private void appendKeyset(
            StringBuilder sql,
            MapSqlParameterSource params,
            RunCursor cursor) {

        if (cursor == null) {
            return;
        }
        sql.append(" AND (r.created_at, r.id) < (:cursorCreatedAt, :cursorId)");
        params.addValue("cursorCreatedAt", SqlTime.toOffsetDateTime(cursor.createdAt()));
        params.addValue("cursorId", cursor.id());
    }

    private RunWithJob mapJoinedRow(ResultSet rs, int rowNum) throws SQLException {
        JobRun run = runRowMapper.mapRow(rs, rowNum);
        return new RunWithJob(
                run,
                rs.getString("job_type"),
                Priority.valueOf(rs.getString("priority")),
                JobStatus.valueOf(rs.getString("job_status")),
                rs.getString("owner_id"));
    }
}
