package com.distributedjobscheduler.application.scheduler;

import com.distributedjobscheduler.infrastructure.config.SchedulerProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SchedulerCoordinatorTest {

    private final LeaderElectionService leader = mock(LeaderElectionService.class);
    private final CronSweepService cron = mock(CronSweepService.class);
    private final DagSweepService dag = mock(DagSweepService.class);
    private final RetrySweepService retry = mock(RetrySweepService.class);
    private final StaleLeaseSweepService stale = mock(StaleLeaseSweepService.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    @Test
    void nonLeaderDoesNotRunAnySweep() {
        SchedulerCoordinator coordinator = coordinator(true);
        when(leader.isLeader()).thenReturn(false);

        coordinator.runSweeps();

        verifyNoInteractions(cron, dag, retry, stale);
    }

    @Test
    void leaderRunsEveryPhaseEvenWhenOneFails() {
        SchedulerCoordinator coordinator = coordinator(true);
        when(leader.isLeader()).thenReturn(true);
        when(cron.sweep()).thenThrow(new IllegalStateException("boom"));
        when(dag.sweep()).thenReturn(new SweepSummary(1, 1));
        when(retry.sweep()).thenReturn(new SweepSummary(1, 1));
        when(stale.sweep()).thenReturn(new SweepSummary(1, 1));

        coordinator.runSweeps();

        verify(dag).sweep();
        verify(retry).sweep();
        verify(stale).sweep();
        assertThat(registry.get("scheduler.sweep.errors")
                .tag("phase", "cron")
                .counter()
                .count()).isEqualTo(1.0);
    }

    @Test
    void disabledSchedulerDoesNotRenewOrSweep() {
        SchedulerCoordinator coordinator = coordinator(false);

        coordinator.renewLeadership();
        coordinator.runSweeps();

        verify(leader, never()).tryAcquireOrRenew();
        verifyNoInteractions(cron, dag, retry, stale);
    }

    @Test
    void shutdownReleasesLeadershipAndStopsSweeps() {
        SchedulerCoordinator coordinator = coordinator(true);

        coordinator.shutdown();

        verify(leader).release();
        coordinator.runSweeps();
        verifyNoInteractions(cron, dag, retry, stale);
    }

    private SchedulerCoordinator coordinator(boolean enabled) {
        return new SchedulerCoordinator(
                properties(enabled),
                leader,
                cron,
                dag,
                retry,
                stale,
                registry);
    }

    private SchedulerProperties properties(boolean enabled) {
        return new SchedulerProperties(
                enabled,
                "test",
                new SchedulerProperties.Leader(Duration.ofSeconds(30), Duration.ofSeconds(5)),
                new SchedulerProperties.Sweep(
                        Duration.ofSeconds(1),
                        new SchedulerProperties.Cron(100)));
    }
}
