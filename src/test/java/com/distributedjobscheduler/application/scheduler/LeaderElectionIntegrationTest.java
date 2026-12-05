package com.distributedjobscheduler.application.scheduler;

import com.distributedjobscheduler.infrastructure.config.SchedulerProperties;
import com.distributedjobscheduler.infrastructure.persistence.SchedulerLeaderLeaseRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import static org.assertj.core.api.Assertions.assertThat;

class LeaderElectionIntegrationTest extends AbstractSchedulerIntegrationTest {

    @Autowired
    private SchedulerLeaderLeaseRepository leaseRepository;

    @Autowired
    private SchedulerProperties properties;

    @Test
    void onlyOneInstanceHoldsLeaseAndFencingTokenAdvances() {
        LeaderElectionService first = service("instance-a");
        LeaderElectionService second = service("instance-b");

        assertThat(first.tryAcquireOrRenew()).isTrue();
        assertThat(first.isLeader()).isTrue();
        long firstToken = currentFencingToken();

        assertThat(second.tryAcquireOrRenew()).isFalse();
        assertThat(second.isLeader()).isFalse();

        assertThat(first.tryAcquireOrRenew()).isTrue();
        assertThat(currentFencingToken()).isGreaterThan(firstToken);
    }

    @Test
    void expiredLeaseCanBeTakenOver() {
        LeaderElectionService first = service("instance-a");
        LeaderElectionService second = service("instance-b");

        assertThat(first.tryAcquireOrRenew()).isTrue();
        jdbc.update("""
                UPDATE scheduler_leader_lease
                SET lease_expires_at = NOW() - INTERVAL '1 second'
                WHERE lease_name = 'primary-scheduler'
                """);

        assertThat(second.tryAcquireOrRenew()).isTrue();
        assertThat(second.isLeader()).isTrue();
        assertThat(first.tryAcquireOrRenew()).isFalse();
        assertThat(first.isLeader()).isFalse();
    }

    @Test
    void releaseMakesLeaseImmediatelyAvailableAndIsOwnerGuarded() {
        LeaderElectionService first = service("instance-a");
        LeaderElectionService second = service("instance-b");

        assertThat(first.tryAcquireOrRenew()).isTrue();
        assertThat(leaseRepository.release("instance-b")).isFalse();

        first.release();

        assertThat(second.tryAcquireOrRenew()).isTrue();
        assertThat(second.isLeader()).isTrue();
    }

    private LeaderElectionService service(String instanceId) {
        return new LeaderElectionService(
                leaseRepository,
                properties,
                new SchedulerInstanceId(instanceId),
                new SimpleMeterRegistry());
    }

    private long currentFencingToken() {
        return leaseRepository.find().orElseThrow().fencingToken();
    }
}
