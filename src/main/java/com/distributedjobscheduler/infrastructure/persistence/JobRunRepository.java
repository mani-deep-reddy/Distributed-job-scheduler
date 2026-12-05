package com.distributedjobscheduler.infrastructure.persistence;

import com.distributedjobscheduler.domain.model.JobRun;
import com.distributedjobscheduler.domain.policy.JobRunStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * JDBC access to job runs.
 *
 * <p>Runs are a hot table: the unique {@code (job_id, scheduled_for)} key prevents
 * duplicate cron ticks/triggers, and cancellation only touches unstarted rows.
 */
@Repository
public class JobRunRepository {

    private static final String RUN_COLUMNS = """
            id, job_id, scheduled_for, next_run_at, status, attempt, claimed_by_instance,
            lease_expires_at, started_at, finished_at, duration_ms, result_summary,
            failure_code, failure_reason, retryable, created_at, updated_at
            """;

    private final NamedParameterJdbcTemplate jdbc;
    private final JobRunRowMapper rowMapper;

    public JobRunRepository(NamedParameterJdbcTemplate jdbc, JobRunRowMapper rowMapper) {
        this.jdbc = jdbc;
        this.rowMapper = rowMapper;
    }

    public void insert(JobRun run) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("id", run.id())
                .addValue("jobId", run.jobId())
                .addValue("scheduledFor", SqlTime.toOffsetDateTime(run.scheduledFor()))
                .addValue("nextRunAt", SqlTime.toOffsetDateTime(run.nextRunAt()))
                .addValue("status", run.status().name())
                .addValue("attempt", run.attempt())
                .addValue("claimedByInstance", run.claimedByInstance())
                .addValue("leaseExpiresAt", SqlTime.toOffsetDateTime(run.leaseExpiresAt()))
                .addValue("startedAt", SqlTime.toOffsetDateTime(run.startedAt()))
                .addValue("finishedAt", SqlTime.toOffsetDateTime(run.finishedAt()))
                .addValue("durationMs", run.durationMs())
                .addValue("resultSummary", run.resultSummary() == null ? null : run.resultSummary().toString())
                .addValue("failureCode", run.failureCode())
                .addValue("failureReason", run.failureReason())
                .addValue("retryable", run.retryable())
                .addValue("createdAt", SqlTime.toOffsetDateTime(run.createdAt()))
                .addValue("updatedAt", SqlTime.toOffsetDateTime(run.updatedAt()));

        jdbc.update("""
                INSERT INTO job_runs (
                    id, job_id, scheduled_for, next_run_at, status, attempt, claimed_by_instance,
                    lease_expires_at, started_at, finished_at, duration_ms, result_summary,
                    failure_code, failure_reason, retryable, created_at, updated_at
                ) VALUES (
                    :id, :jobId, :scheduledFor, :nextRunAt, :status, :attempt, :claimedByInstance,
                    :leaseExpiresAt, :startedAt, :finishedAt, :durationMs,
                    CAST(:resultSummary AS jsonb), :failureCode, :failureReason, :retryable,
                    :createdAt, :updatedAt
                )
                """, params);
    }

    public Optional<JobRun> findById(UUID id) {
        return jdbc.query(
                        "SELECT " + RUN_COLUMNS + " FROM job_runs WHERE id = :id",
                        new MapSqlParameterSource("id", id),
                        rowMapper)
                .stream()
                .findFirst();
    }

    public List<JobRun> findByJobId(UUID jobId) {
        return jdbc.query(
                "SELECT " + RUN_COLUMNS
                        + " FROM job_runs WHERE job_id = :jobId ORDER BY scheduled_for DESC, id DESC",
                new MapSqlParameterSource("jobId", jobId),
                rowMapper);
    }

    public int cancelUnstarted(
            UUID jobId,
            String failureCode,
            String failureReason,
            Instant updatedAt) {
        // Only WAITING_DEPS/PENDING rows are touched. RUNNING rows are in-flight
        // and must never be mutated by cancellation in v1.
        return jdbc.update("""
                UPDATE job_runs
                SET status = :cancelledStatus,
                    failure_code = :failureCode,
                    failure_reason = :failureReason,
                    retryable = FALSE,
                    updated_at = :updatedAt
                WHERE job_id = :jobId
                  AND status IN (:waitingDeps, :pending)
                """,
                new MapSqlParameterSource()
                        .addValue("cancelledStatus", JobRunStatus.CANCELLED.name())
                        .addValue("waitingDeps", JobRunStatus.WAITING_DEPS.name())
                        .addValue("pending", JobRunStatus.PENDING.name())
                        .addValue("failureCode", failureCode)
                        .addValue("failureReason", failureReason)
                        .addValue("jobId", jobId)
                        .addValue("updatedAt", SqlTime.toOffsetDateTime(updatedAt)));
    }
}
