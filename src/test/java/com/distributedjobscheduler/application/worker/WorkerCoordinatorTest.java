package com.distributedjobscheduler.application.worker;

import com.distributedjobscheduler.domain.model.ClaimedRun;
import com.distributedjobscheduler.domain.model.JobRun;
import com.distributedjobscheduler.domain.policy.Priority;
import com.distributedjobscheduler.domain.policy.RetryPolicy;
import com.distributedjobscheduler.domain.policy.ScheduleType;
import com.distributedjobscheduler.infrastructure.config.WorkerProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class WorkerCoordinatorTest {

    private final RunClaimService claimService = mock(RunClaimService.class);
    private final ExecutionDispatcher dispatcher = mock(ExecutionDispatcher.class);
    private final LeaseHeartbeatManager heartbeatManager = mock(LeaseHeartbeatManager.class);

    @Test
    void claimsOnlyAvailableCapacityAndSubmitsEveryRun() {
        WorkerProperties properties = properties(true);
        WorkerCoordinator coordinator = coordinator(properties);
        when(dispatcher.isAcceptingWork()).thenReturn(true);
        when(dispatcher.availableSlots()).thenReturn(2);
        List<ClaimedRun> claimed = List.of(claimedRun(), claimedRun());
        when(claimService.claimDueRuns(2)).thenReturn(claimed);
        when(dispatcher.submit(any(ClaimedRun.class))).thenReturn(true);

        coordinator.poll();

        verify(claimService).claimDueRuns(2);
        verify(dispatcher).submit(claimed.get(0));
        verify(dispatcher).submit(claimed.get(1));
    }

    @Test
    void doesNotClaimWhenDisabledOrDraining() {
        WorkerProperties disabled = properties(false);
        coordinator(disabled).poll();
        verifyNoInteractions(claimService);

        WorkerCoordinator draining = coordinator(properties(true));
        when(dispatcher.isAcceptingWork()).thenReturn(false);
        draining.poll();
        verifyNoInteractions(claimService);
    }

    @Test
    void doesNotClaimWithoutCapacity() {
        WorkerCoordinator coordinator = coordinator(properties(true));
        when(dispatcher.isAcceptingWork()).thenReturn(true);
        when(dispatcher.availableSlots()).thenReturn(0);

        coordinator.poll();

        verify(claimService, never()).claimDueRuns(anyInt());
    }

    @Test
    void claimFailureDoesNotEscapePoll() {
        WorkerCoordinator coordinator = coordinator(properties(true));
        when(dispatcher.isAcceptingWork()).thenReturn(true);
        when(dispatcher.availableSlots()).thenReturn(2);
        when(claimService.claimDueRuns(2)).thenThrow(new IllegalStateException("db down"));

        coordinator.poll();

        verify(dispatcher, never()).submit(any(ClaimedRun.class));
    }

    @Test
    void shutdownStopsDispatchDrainsAndStopsHeartbeat() {
        WorkerProperties properties = properties(true);
        WorkerCoordinator coordinator = coordinator(properties);

        coordinator.shutdown();

        verify(dispatcher).beginShutdown();
        verify(dispatcher).awaitTermination(properties.shutdownGrace());
        verify(heartbeatManager).stop();
    }

    private WorkerCoordinator coordinator(WorkerProperties properties) {
        return new WorkerCoordinator(
                properties,
                claimService,
                dispatcher,
                heartbeatManager,
                new SimpleMeterRegistry());
    }

    private WorkerProperties properties(boolean enabled) {
        return new WorkerProperties(
                enabled,
                "worker-test",
                Duration.ofMillis(250),
                4,
                4,
                Duration.ofSeconds(30),
                Duration.ofSeconds(10),
                Duration.ofSeconds(5),
                Duration.ofSeconds(30),
                Duration.ofSeconds(60),
                new WorkerProperties.Retry(Duration.ofMinutes(1), 0.0));
    }

    private ClaimedRun claimedRun() {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        JobRun run = JobRun.initial(UUID.randomUUID(), UUID.randomUUID(), now, false, now);
        return new ClaimedRun(
                run,
                "NO_OP",
                com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode(),
                ScheduleType.ONE_OFF,
                Priority.HIGH,
                RetryPolicy.DEFAULT);
    }
}
