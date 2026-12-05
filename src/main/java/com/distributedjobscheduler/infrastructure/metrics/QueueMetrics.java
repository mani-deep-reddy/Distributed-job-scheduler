package com.distributedjobscheduler.infrastructure.metrics;

import com.distributedjobscheduler.domain.policy.Priority;
import com.distributedjobscheduler.infrastructure.persistence.PendingQueueSnapshot;
import com.distributedjobscheduler.infrastructure.persistence.RunInspectionRepository;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Publishes pending queue depth and oldest wait per priority.
 *
 * <p>Gauges read cached atomics rather than querying PostgreSQL on every scrape;
 * a short scheduled refresh keeps the values fresh without putting the dashboard
 * scrape cadence on the database. {@link #refresh()} is public so tests can make
 * the snapshot deterministic.
 */
@Component
public class QueueMetrics {

    private static final Logger log = LoggerFactory.getLogger(QueueMetrics.class);

    private final RunInspectionRepository runRepository;
    private final Clock clock;
    private final Map<Priority, AtomicLong> pendingCounts = new EnumMap<>(Priority.class);
    private final Map<Priority, AtomicLong> oldestAgeMillis = new EnumMap<>(Priority.class);
    private final AtomicLong totalPending = new AtomicLong();

    public QueueMetrics(
            RunInspectionRepository runRepository,
            Clock clock,
            MeterRegistry meterRegistry) {
        this.runRepository = runRepository;
        this.clock = clock;

        for (Priority priority : Priority.values()) {
            AtomicLong count = new AtomicLong();
            AtomicLong oldestAge = new AtomicLong();
            pendingCounts.put(priority, count);
            oldestAgeMillis.put(priority, oldestAge);

            Gauge.builder("job.runs.pending", count, AtomicLong::get)
                    .description("PENDING runs waiting to be claimed")
                    .tag("priority", priority.name())
                    .register(meterRegistry);
            Gauge.builder("job.runs.oldest.pending.age.seconds",
                            oldestAge, value -> value.get() / 1000.0)
                    .description("Age of the oldest PENDING run by priority")
                    .tag("priority", priority.name())
                    .register(meterRegistry);
        }

        Gauge.builder("job.runs.pending.total", totalPending, AtomicLong::get)
                .description("Total PENDING runs waiting to be claimed")
                .register(meterRegistry);
    }

    @Scheduled(fixedDelayString = "${api.metrics.queue-refresh-interval:15s}")
    public void refresh() {
        try {
            List<PendingQueueSnapshot> snapshots = runRepository.pendingQueueSnapshot(
                    clock.instant());
            long total = 0L;
            // Reset every tier first so a priority that just drained reports zero
            // instead of retaining its previous snapshot.
            for (Priority priority : Priority.values()) {
                pendingCounts.get(priority).set(0L);
                oldestAgeMillis.get(priority).set(0L);
            }
            for (PendingQueueSnapshot snapshot : snapshots) {
                pendingCounts.get(snapshot.priority()).set(snapshot.pendingCount());
                oldestAgeMillis.get(snapshot.priority()).set(
                        Math.round(snapshot.oldestAgeSeconds() * 1000.0));
                total += snapshot.pendingCount();
            }
            totalPending.set(total);
        } catch (RuntimeException e) {
            // Metrics must never take down the app; keep the last good snapshot.
            log.warn("Could not refresh queue metrics: {}", e.getMessage());
        }
    }
}
