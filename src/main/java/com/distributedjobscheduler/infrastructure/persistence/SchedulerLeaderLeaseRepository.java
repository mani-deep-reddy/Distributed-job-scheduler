package com.distributedjobscheduler.infrastructure.persistence;

import com.distributedjobscheduler.domain.model.LeaderLease;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Native SQL for the singleton coordinator lease.
 *
 * <p>Election is a single conditional UPDATE so all contenders race on the same
 * row without an application-level lock. {@code fencing_token} advances on every
 * successful acquisition/renewal, giving later writes a monotonic generation.
 */
@Repository
public class SchedulerLeaderLeaseRepository {

    private static final String LEASE_NAME = "primary-scheduler";

    private final NamedParameterJdbcTemplate jdbc;

    public SchedulerLeaderLeaseRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Atomically acquires the lease when it is unowned/expired, or renews it when
     * this instance already owns it.
     *
     * <p>{@code NOW()} is deliberately evaluated by PostgreSQL: comparing
     * application clocks across nodes would let skew extend or steal a lease.
     */
    public boolean tryAcquireOrRenew(String instanceId, Duration leaseDuration) {
        int rows = jdbc.update("""
                UPDATE scheduler_leader_lease
                SET leader_instance_id = :instanceId,
                    lease_expires_at = NOW() + (:leaseDurationMs * INTERVAL '1 millisecond'),
                    fencing_token = fencing_token + 1,
                    updated_at = NOW()
                WHERE lease_name = :leaseName
                  AND (leader_instance_id = :instanceId OR lease_expires_at <= NOW())
                """,
                new MapSqlParameterSource()
                        .addValue("leaseName", LEASE_NAME)
                        .addValue("instanceId", instanceId)
                        .addValue("leaseDurationMs", leaseDuration.toMillis()));
        return rows == 1;
    }

    /**
     * Releases the lease immediately so another node can take over without waiting
     * for normal expiry.
     *
     * <p>The owner predicate prevents a stepped-down leader from releasing the
     * lease of a successor that already acquired it.
     */
    public boolean release(String instanceId) {
        int rows = jdbc.update("""
                UPDATE scheduler_leader_lease
                SET lease_expires_at = NOW(),
                    updated_at = NOW()
                WHERE lease_name = :leaseName
                  AND leader_instance_id = :instanceId
                """,
                new MapSqlParameterSource()
                        .addValue("leaseName", LEASE_NAME)
                        .addValue("instanceId", instanceId));
        return rows == 1;
    }

    public Optional<LeaderLease> find() {
        return jdbc.query("""
                SELECT lease_name, leader_instance_id, lease_expires_at, fencing_token, updated_at
                FROM scheduler_leader_lease
                WHERE lease_name = :leaseName
                """,
                new MapSqlParameterSource("leaseName", LEASE_NAME),
                (rs, rowNum) -> new LeaderLease(
                        rs.getString("lease_name"),
                        rs.getString("leader_instance_id"),
                        SqlTime.toInstant(rs.getObject("lease_expires_at", OffsetDateTime.class)),
                        rs.getLong("fencing_token"),
                        SqlTime.toInstant(rs.getObject("updated_at", OffsetDateTime.class))))
                .stream()
                .findFirst();
    }
}
