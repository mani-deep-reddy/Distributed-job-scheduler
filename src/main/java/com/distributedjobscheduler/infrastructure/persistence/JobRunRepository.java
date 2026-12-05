package com.distributedjobscheduler.infrastructure.persistence;

import com.distributedjobscheduler.domain.model.JobRun;
import com.distributedjobscheduler.domain.policy.JobFailureCode;
import com.distributedjobscheduler.domain.policy.JobRunStatus;
import java.time.Instant;
import java.util.Collection;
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

    /**
     * Inserts a cron tick at most once.
     *
     * <p>Leader handoffs can run the same tick concurrently; the unique
     * {@code (job_id, scheduled_for)} constraint plus {@code ON CONFLICT DO NOTHING}
     * makes materialization idempotent.
     */
    public boolean insertCronTickIfAbsent(UUID jobId, Instant scheduledFor, Instant now) {
        int rows = jdbc.update("""
                INSERT INTO job_runs (
                    id, job_id, scheduled_for, next_run_at, status, attempt,
                    retryable, created_at, updated_at
                ) VALUES (
                    :id, :jobId, :scheduledFor, :scheduledFor, :pending, 0,
                    TRUE, :now, :now
                )
                ON CONFLICT (job_id, scheduled_for) DO NOTHING
                """,
                new MapSqlParameterSource()
                        .addValue("id", UUID.randomUUID())
                        .addValue("jobId", jobId)
                        .addValue("scheduledFor", SqlTime.toOffsetDateTime(scheduledFor))
                        .addValue("pending", JobRunStatus.PENDING.name())
                        .addValue("now", SqlTime.toOffsetDateTime(now)));
        return rows == 1;
    }

    public List<JobRun> findByStatus(JobRunStatus status) {
        return jdbc.query(
                "SELECT " + RUN_COLUMNS
                        + " FROM job_runs WHERE status = :status ORDER BY scheduled_for ASC, id ASC",
                new MapSqlParameterSource("status", status.name()),
                rowMapper);
    }

    public List<JobRun> findByJobIds(Collection<UUID> jobIds) {
        if (jobIds.isEmpty()) {
            return List.of();
        }
        return jdbc.query(
                "SELECT " + RUN_COLUMNS
                        + " FROM job_runs WHERE job_id IN (:jobIds)"
                        + " ORDER BY job_id, scheduled_for DESC, id DESC",
                new MapSqlParameterSource("jobIds", jobIds),
                rowMapper);
    }

    /**
     * Transitions an unstarted DAG run under a WAITING_DEPS fence.
     *
     * <p>The status predicate ensures a concurrent promotion/failure cannot be
     * overwritten by a stale sweep snapshot.
     */
    public boolean transitionWaitingRun(
            UUID runId,
            JobRunStatus targetStatus,
            Instant nextRunAt,
            String failureCode,
            String failureReason,
            boolean retryable,
            Instant finishedAt,
            Instant updatedAt) {
        int rows = jdbc.update("""
                UPDATE job_runs
                SET status = :targetStatus,
                    next_run_at = :nextRunAt,
                    failure_code = :failureCode,
                    failure_reason = :failureReason,
                    retryable = :retryable,
                    finished_at = :finishedAt,
                    updated_at = :updatedAt
                WHERE id = :runId
                  AND status = 'WAITING_DEPS'
                """,
                new MapSqlParameterSource()
                        .addValue("runId", runId)
                        .addValue("targetStatus", targetStatus.name())
                        .addValue("nextRunAt", SqlTime.toOffsetDateTime(nextRunAt))
                        .addValue("failureCode", failureCode)
                        .addValue("failureReason", failureReason)
                        .addValue("retryable", retryable)
                        .addValue("finishedAt", SqlTime.toOffsetDateTime(finishedAt))
                        .addValue("updatedAt", SqlTime.toOffsetDateTime(updatedAt)));
        return rows == 1;
    }

    /** Promotes retry waits whose backoff elapsed; attempt budget is unchanged. */
    public int promoteDueRetryRuns(Instant now) {
        return jdbc.update("""
                UPDATE job_runs
                SET status = :pendingStatus,
                    updated_at = :now
                WHERE status = :retryWaitStatus
                  AND next_run_at <= :now
                """,
                new MapSqlParameterSource()
                        .addValue("pendingStatus", JobRunStatus.PENDING.name())
                        .addValue("retryWaitStatus", JobRunStatus.RETRY_WAIT.name())
                        .addValue("now", SqlTime.toOffsetDateTime(now)));
    }

    /**
     * Reclaims runs whose worker lease expired.
     *
     * <p>Requeued runs decrement {@code attempt} so a crash does not consume a user
     * retry. Exhausted runs go to the terminal DLQ state. The RUNNING + expired
     * predicate is the ownership fence: a late worker heartbeat/commit will affect
     * zero rows after this update.
     */
    public int sweepExpiredLeases(Instant now) {
        return jdbc.update("""
                UPDATE job_runs r
                SET status = CASE WHEN r.attempt <= j.max_retries
                                  THEN :pendingStatus ELSE :failedStatus END,
                    next_run_at = CASE WHEN r.attempt <= j.max_retries
                                       THEN :now ELSE r.next_run_at END,
                    attempt = CASE WHEN r.attempt <= j.max_retries
                                   THEN GREATEST(r.attempt - 1, 0) ELSE r.attempt END,
                    claimed_by_instance = NULL,
                    lease_expires_at = NULL,
                    heartbeat_at = NULL,
                    finished_at = CASE WHEN r.attempt <= j.max_retries
                                       THEN NULL ELSE :now END,
                    duration_ms = CASE WHEN r.attempt <= j.max_retries
                                       THEN NULL
                                       ELSE (EXTRACT(EPOCH FROM
                                           (CAST(:now AS timestamptz)
                                            - COALESCE(r.started_at, r.created_at))) * 1000)::bigint
                                  END,
                    failure_code = CASE WHEN r.attempt <= j.max_retries
                                        THEN NULL ELSE :leaseExpired END,
                    failure_reason = CASE WHEN r.attempt <= j.max_retries
                                          THEN NULL ELSE :leaseExpiredReason END,
                    retryable = CASE WHEN r.attempt <= j.max_retries
                                     THEN TRUE ELSE FALSE END,
                    updated_at = :now
                FROM jobs j
                WHERE r.job_id = j.id
                  AND r.status = :runningStatus
                  AND r.lease_expires_at < :now
                """,
                new MapSqlParameterSource()
                        .addValue("pendingStatus", JobRunStatus.PENDING.name())
                        .addValue("failedStatus", JobRunStatus.FAILED.name())
                        .addValue("runningStatus", JobRunStatus.RUNNING.name())
                        .addValue("leaseExpired", JobFailureCode.LEASE_EXPIRED)
                        .addValue("leaseExpiredReason",
                                "Worker lease expired before the run completed")
                        .addValue("now", SqlTime.toOffsetDateTime(now)));
    }
}
