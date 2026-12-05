package com.distributedjobscheduler.application.worker;

import com.distributedjobscheduler.infrastructure.config.WorkerProperties;
import com.distributedjobscheduler.infrastructure.persistence.WorkerRunRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Renews leases for tasks that are still executing on this worker.
 *
 * <p>Renewal is fenced by {@code status = 'RUNNING' AND claimed_by_instance = ...}.
 * If the scheduler reclaimed an expired lease, the renewal returns zero rows and
 * the registered callback interrupts the local task so it stops doing work whose
 * result can no longer be committed.
 */
@Component
public class LeaseHeartbeatManager {

    private static final Logger log = LoggerFactory.getLogger(LeaseHeartbeatManager.class);

    private final WorkerRunRepository runRepository;
    private final WorkerInstanceId workerInstanceId;
    private final WorkerProperties properties;
    private final Clock clock;
    private final Map<UUID, Runnable> leaseLostCallbacks = new ConcurrentHashMap<>();
    private final AtomicBoolean running = new AtomicBoolean(true);
    private final Counter leaseLost;

    public LeaseHeartbeatManager(
            WorkerRunRepository runRepository,
            WorkerInstanceId workerInstanceId,
            WorkerProperties properties,
            Clock clock,
            MeterRegistry meterRegistry) {
        this.runRepository = runRepository;
        this.workerInstanceId = workerInstanceId;
        this.properties = properties;
        this.clock = clock;
        this.leaseLost = Counter.builder("job.runs.heartbeat.lost")
                .description("Active tasks whose lease could no longer be renewed")
                .register(meterRegistry);
    }

    public void register(UUID runId, Runnable onLeaseLost) {
        leaseLostCallbacks.put(runId, onLeaseLost);
    }

    public void unregister(UUID runId) {
        leaseLostCallbacks.remove(runId);
    }

    public int activeLeaseCount() {
        return leaseLostCallbacks.size();
    }

    @Scheduled(fixedDelayString = "${worker.heartbeat-interval:10s}")
    public void renewActiveLeases() {
        if (!running.get()) {
            return;
        }
        Instant now = clock.instant();
        // Snapshot to avoid holding the map while renewing; registrations can
        // change as tasks finish concurrently.
        for (Map.Entry<UUID, Runnable> entry : Map.copyOf(leaseLostCallbacks).entrySet()) {
            UUID runId = entry.getKey();
            try {
                boolean renewed = runRepository.renewLease(
                        runId,
                        workerInstanceId.value(),
                        properties.leaseDuration(),
                        now);
                if (!renewed && leaseLostCallbacks.remove(runId, entry.getValue())) {
                    leaseLost.increment();
                    log.warn("Lease lost for run {}; interrupting local task", runId);
                    entry.getValue().run();
                }
            } catch (RuntimeException e) {
                // A transient database error is not proof of lease loss. Keep the
                // registration and try again on the next heartbeat.
                log.warn("Lease renewal failed for run {}: {}", runId, e.getMessage());
            }
        }
    }

    @PreDestroy
    public void stop() {
        running.set(false);
        leaseLostCallbacks.clear();
    }
}
