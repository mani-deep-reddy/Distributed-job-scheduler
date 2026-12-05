package com.distributedjobscheduler.infrastructure.metrics;

import com.distributedjobscheduler.application.scheduler.LeaderElectionService;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

/**
 * Surfaces scheduler leadership in {@code /actuator/health}.
 *
 * <p>The component is always {@code UP}: being a follower is a healthy state. The
 * {@code leader}/{@code role} details let operators see which instance is running
 * sweeps after a failover.
 */
@Component
public class SchedulerHealthIndicator implements HealthIndicator {

    private final LeaderElectionService leaderElection;

    public SchedulerHealthIndicator(LeaderElectionService leaderElection) {
        this.leaderElection = leaderElection;
    }

    @Override
    public Health health() {
        boolean leader = leaderElection.isLeader();
        return Health.up()
                .withDetail("leader", leader)
                .withDetail("role", leader ? "leader" : "follower")
                .build();
    }
}
