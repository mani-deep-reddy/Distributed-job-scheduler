package com.distributedjobscheduler.infrastructure.persistence;

import com.distributedjobscheduler.domain.JobStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Repository
public class JobDependencyRepository {

    private final NamedParameterJdbcTemplate jdbc;

    public JobDependencyRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insertAll(UUID jobId, Collection<UUID> dependsOnJobIds, Instant createdAt) {
        if (dependsOnJobIds.isEmpty()) {
            return;
        }
        List<SqlParameterSource> batch = new ArrayList<>(dependsOnJobIds.size());
        for (UUID dependsOnJobId : dependsOnJobIds) {
            batch.add(new MapSqlParameterSource()
                    .addValue("jobId", jobId)
                    .addValue("dependsOnJobId", dependsOnJobId)
                    .addValue("createdAt", SqlTime.toOffsetDateTime(createdAt)));
        }
        jdbc.batchUpdate("""
                INSERT INTO job_dependencies (job_id, depends_on_job_id, created_at)
                VALUES (:jobId, :dependsOnJobId, :createdAt)
                """, batch.toArray(SqlParameterSource[]::new));
    }

    public List<UUID> findDependsOn(UUID jobId) {
        return jdbc.queryForList("""
                SELECT depends_on_job_id
                FROM job_dependencies
                WHERE job_id = :jobId
                ORDER BY depends_on_job_id
                """,
                new MapSqlParameterSource("jobId", jobId),
                UUID.class);
    }

    public Map<UUID, List<UUID>> findDependsOnByJobIds(Collection<UUID> jobIds) {
        if (jobIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, List<UUID>> result = new LinkedHashMap<>();
        jdbc.query("""
                SELECT job_id, depends_on_job_id
                FROM job_dependencies
                WHERE job_id IN (:jobIds)
                ORDER BY job_id, depends_on_job_id
                """,
                new MapSqlParameterSource("jobIds", jobIds),
                rs -> {
                    UUID jobId = rs.getObject("job_id", UUID.class);
                    result.computeIfAbsent(jobId, ignored -> new ArrayList<>())
                            .add(rs.getObject("depends_on_job_id", UUID.class));
                });
        return result;
    }

    public boolean hasDependencies(UUID jobId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM job_dependencies WHERE job_id = :jobId",
                new MapSqlParameterSource("jobId", jobId),
                Integer.class);
        return count != null && count > 0;
    }

    public List<UUID> findUnsatisfiedUpstreamJobIds(UUID jobId) {
        return jdbc.queryForList("""
                SELECT d.depends_on_job_id
                FROM job_dependencies d
                LEFT JOIN jobs j ON j.id = d.depends_on_job_id
                WHERE d.job_id = :jobId
                  AND (
                      j.id IS NULL
                      OR NOT (
                          j.status = 'COMPLETED'
                          OR EXISTS (
                              SELECT 1
                              FROM job_runs r
                              WHERE r.job_id = d.depends_on_job_id
                                AND r.status = 'SUCCEEDED'
                          )
                      )
                  )
                ORDER BY d.depends_on_job_id
                """,
                new MapSqlParameterSource("jobId", jobId),
                UUID.class);
    }

    public List<UpstreamJobState> findUpstreamStates(UUID jobId) {
        return jdbc.query("""
                SELECT j.id,
                       j.owner_id,
                       j.status,
                       (
                           j.status = 'COMPLETED'
                           OR EXISTS (
                               SELECT 1
                               FROM job_runs r
                               WHERE r.job_id = j.id
                                 AND r.status IN ('RUNNING', 'SUCCEEDED', 'FAILED')
                           )
                       ) AS already_ran,
                       EXISTS (
                           SELECT 1
                           FROM job_runs r
                           WHERE r.job_id = j.id
                             AND r.status IN ('WAITING_DEPS', 'PENDING')
                       ) AS has_unstarted_runs
                FROM job_dependencies d
                JOIN jobs j ON j.id = d.depends_on_job_id
                WHERE d.job_id = :jobId
                ORDER BY j.id
                """,
                new MapSqlParameterSource("jobId", jobId),
                (rs, rowNum) -> new UpstreamJobState(
                        rs.getObject("id", UUID.class),
                        rs.getString("owner_id"),
                        JobStatus.valueOf(rs.getString("status")),
                        rs.getBoolean("already_ran"),
                        rs.getBoolean("has_unstarted_runs")));
    }
}
