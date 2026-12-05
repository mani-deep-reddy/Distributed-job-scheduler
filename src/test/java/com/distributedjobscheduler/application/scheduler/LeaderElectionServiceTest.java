package com.distributedjobscheduler.application.scheduler;

import com.distributedjobscheduler.infrastructure.config.SchedulerProperties;
import com.distributedjobscheduler.infrastructure.persistence.SchedulerLeaderLeaseRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LeaderElectionServiceTest {

    private final SchedulerLeaderLeaseRepository repository =
            mock(SchedulerLeaderLeaseRepository.class);

    @Test
    void renewalFailureStepsDownImmediately() {
        when(repository.tryAcquireOrRenew(anyString(), any(Duration.class)))
                .thenReturn(true)
                .thenThrow(new DataAccessResourceFailureException("database down"));

        LeaderElectionService service = service("instance-a");

        assertThat(service.tryAcquireOrRenew()).isTrue();
        assertThat(service.tryAcquireOrRenew()).isFalse();
        assertThat(service.isLeader()).isFalse();
    }

    @Test
    void releaseIsSkippedWhenNotLeader() {
        LeaderElectionService service = service("instance-a");

        service.release();

        verify(repository, never()).release(anyString());
    }

    @Test
    void releaseRunsOnceForALeader() {
        when(repository.tryAcquireOrRenew(anyString(), any(Duration.class))).thenReturn(true);
        when(repository.release("instance-a")).thenReturn(true);

        LeaderElectionService service = service("instance-a");
        assertThat(service.tryAcquireOrRenew()).isTrue();

        service.release();
        service.release();

        verify(repository, times(1)).release("instance-a");
    }

    private LeaderElectionService service(String instanceId) {
        return new LeaderElectionService(
                repository,
                properties(),
                new SchedulerInstanceId(instanceId),
                new SimpleMeterRegistry());
    }

    private SchedulerProperties properties() {
        return new SchedulerProperties(
                true,
                "test",
                new SchedulerProperties.Leader(Duration.ofSeconds(30), Duration.ofSeconds(5)),
                new SchedulerProperties.Sweep(
                        Duration.ofSeconds(1),
                        new SchedulerProperties.Cron(100)));
    }
}
