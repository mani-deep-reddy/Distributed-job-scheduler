package com.distributedjobscheduler.application.worker;

import com.distributedjobscheduler.domain.model.ClaimedRun;
import com.distributedjobscheduler.infrastructure.config.WorkerProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Polls only when local capacity exists, then hands claimed runs to the
 * dispatcher.
 *
 * <p>Claiming is capacity-gated so a burst of due work cannot fill the bounded
 * executor or hold more HikariCP connections than the worker can execute.
 */
@Component
public class WorkerCoordinator {

    private static final Logger log = LoggerFactory.getLogger(WorkerCoordinator.class);

    private final WorkerProperties properties;
    private final RunClaimService claimService;
    private final ExecutionDispatcher dispatcher;
    private final LeaseHeartbeatManager heartbeatManager;
    private final Counter claimed;

    public WorkerCoordinator(
            WorkerProperties properties,
            RunClaimService claimService,
            ExecutionDispatcher dispatcher,
            LeaseHeartbeatManager heartbeatManager,
            MeterRegistry meterRegistry) {
        this.properties = properties;
        this.claimService = claimService;
        this.dispatcher = dispatcher;
        this.heartbeatManager = heartbeatManager;
        this.claimed = Counter.builder("worker.runs.claimed")
                .description("Runs claimed by this worker")
                .register(meterRegistry);
    }

    @Scheduled(fixedDelayString = "${worker.poll-interval:250ms}")
    public void poll() {
        if (!properties.enabled() || !dispatcher.isAcceptingWork()) {
            return;
        }
        int capacity = dispatcher.availableSlots();
        if (capacity <= 0) {
            return;
        }

        List<ClaimedRun> claimedRuns;
        try {
            claimedRuns = claimService.claimDueRuns(capacity);
        } catch (RuntimeException e) {
            // A transient claim failure must not kill the poll loop.
            log.error("Worker claim failed", e);
            return;
        }

        if (!claimedRuns.isEmpty()) {
            claimed.increment(claimedRuns.size());
        }
        for (ClaimedRun claimedRun : claimedRuns) {
            if (!dispatcher.submit(claimedRun)) {
                // Capacity/shutdown raced the claim. The lease remains and the
                // scheduler's stale-lease sweeper will recover the run.
                log.warn("Could not dispatch claimed run {}", claimedRun.run().id());
            }
        }
    }

    @PreDestroy
    public void shutdown() {
        if (!properties.enabled()) {
            return;
        }
        dispatcher.beginShutdown();
        try {
            dispatcher.awaitTermination(properties.shutdownGrace());
        } finally {
            heartbeatManager.stop();
        }
    }
}
