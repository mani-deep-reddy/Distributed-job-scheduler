package com.distributedjobscheduler.application.scheduler;

import com.distributedjobscheduler.infrastructure.config.SchedulerProperties;
import com.distributedjobscheduler.infrastructure.persistence.SchedulerLeaderLeaseRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

/**
 * Maintains this process's view of coordinator leadership.
 *
 * <p>The local flag is deliberately conservative: any failed renewal or database
 * error steps the node down immediately, even though the database lease may still
 * look valid. This prevents a partitioned leader from running sweeps on stale
 * ownership.
 */
@Service
public class LeaderElectionService {

    private static final Logger log = LoggerFactory.getLogger(LeaderElectionService.class);

    private final SchedulerLeaderLeaseRepository leaseRepository;
    private final SchedulerProperties properties;
    private final SchedulerInstanceId instanceId;
    private final AtomicBoolean leader = new AtomicBoolean(false);
    private final Counter transitions;

    public LeaderElectionService(
            SchedulerLeaderLeaseRepository leaseRepository,
            SchedulerProperties properties,
            SchedulerInstanceId instanceId,
            MeterRegistry meterRegistry) {
        this.leaseRepository = leaseRepository;
        this.properties = properties;
        this.instanceId = instanceId;
        this.transitions = Counter.builder("scheduler.leader.transitions")
                .description("Number of times this instance became the coordinator leader")
                .register(meterRegistry);
        Gauge.builder("scheduler.is.leader", leader, value -> value.get() ? 1.0 : 0.0)
                .description("1 when this instance currently owns the scheduler lease")
                .register(meterRegistry);
    }

    /**
     * Attempts to acquire or renew the singleton lease.
     *
     * @return {@code true} only when this instance currently owns the lease
     */
    public boolean tryAcquireOrRenew() {
        try {
            boolean wasLeader = leader.get();
            boolean acquired = leaseRepository.tryAcquireOrRenew(
                    instanceId.value(), properties.leader().leaseDuration());
            leader.set(acquired);

            if (!wasLeader && acquired) {
                transitions.increment();
                log.info("Acquired scheduler leadership as {}", instanceId.value());
            } else if (wasLeader && !acquired) {
                log.warn("Lost scheduler leadership; sweeps are paused on this instance");
            }
            return acquired;
        } catch (DataAccessException e) {
            stepDown("Scheduler lease renewal failed", e);
            return false;
        }
    }

    public boolean isLeader() {
        return leader.get();
    }

    /**
     * Best-effort release used on graceful shutdown. A non-leader deliberately
     * performs no write so it cannot shorten a real leader's lease.
     */
    public void release() {
        if (!leader.getAndSet(false)) {
            return;
        }
        try {
            leaseRepository.release(instanceId.value());
            log.info("Released scheduler leadership for {}", instanceId.value());
        } catch (DataAccessException e) {
            // Shutdown must continue even if the database is unavailable; the lease
            // will expire naturally and failover will still happen.
            log.warn("Could not release scheduler lease on shutdown", e);
        }
    }

    private void stepDown(String message, Exception cause) {
        if (leader.getAndSet(false)) {
            log.warn("{}; stepping down", message, cause);
        }
    }
}
