package com.distributedjobscheduler.application.scheduler;

import com.distributedjobscheduler.infrastructure.config.SchedulerProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.annotation.PreDestroy;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Leader-gated orchestration for all due-now sweeps.
 *
 * <p>Phases are isolated: a failure in one phase is counted and logged, then the
 * remaining phases still run. Non-leaders never enter a sweep.
 */
@Component
public class SchedulerCoordinator {

    private static final Logger log = LoggerFactory.getLogger(SchedulerCoordinator.class);

    private final SchedulerProperties properties;
    private final LeaderElectionService leaderElection;
    private final CronSweepService cronSweep;
    private final DagSweepService dagSweep;
    private final RetrySweepService retrySweep;
    private final StaleLeaseSweepService staleLeaseSweep;
    private final MeterRegistry meterRegistry;
    private final Map<SweepPhase, Timer> sweepTimers = new EnumMap<>(SweepPhase.class);
    private final Map<SweepPhase, Counter> sweepErrors = new EnumMap<>(SweepPhase.class);
    private final Counter staleLeaseReclaimed;
    private final AtomicBoolean running = new AtomicBoolean(true);

    public SchedulerCoordinator(
            SchedulerProperties properties,
            LeaderElectionService leaderElection,
            CronSweepService cronSweep,
            DagSweepService dagSweep,
            RetrySweepService retrySweep,
            StaleLeaseSweepService staleLeaseSweep,
            MeterRegistry meterRegistry) {
        this.properties = properties;
        this.leaderElection = leaderElection;
        this.cronSweep = cronSweep;
        this.dagSweep = dagSweep;
        this.retrySweep = retrySweep;
        this.staleLeaseSweep = staleLeaseSweep;
        this.meterRegistry = meterRegistry;

        for (SweepPhase phase : SweepPhase.values()) {
            String tag = phase.name().toLowerCase(Locale.ROOT);
            sweepTimers.put(phase, Timer.builder("scheduler.sweep.duration")
                    .tag("phase", tag)
                    .register(meterRegistry));
            sweepErrors.put(phase, Counter.builder("scheduler.sweep.errors")
                    .tag("phase", tag)
                    .register(meterRegistry));
        }
        this.staleLeaseReclaimed = Counter.builder("job.runs.stale.lease.reclaimed")
                .description("Number of expired worker leases reclaimed by the leader")
                .register(meterRegistry);
    }

    @Scheduled(fixedDelayString = "${scheduler.leader.renew-interval:5s}")
    public void renewLeadership() {
        if (!running.get() || !properties.enabled()) {
            return;
        }
        leaderElection.tryAcquireOrRenew();
    }

    @Scheduled(fixedDelayString = "${scheduler.sweep.interval:1s}")
    public void runSweeps() {
        if (!running.get() || !properties.enabled() || !leaderElection.isLeader()) {
            return;
        }

        runPhase(SweepPhase.CRON, cronSweep::sweep);
        runPhase(SweepPhase.DAG, dagSweep::sweep);
        runPhase(SweepPhase.RETRY, retrySweep::sweep);

        SweepSummary stale = runPhase(SweepPhase.STALE_LEASE, staleLeaseSweep::sweep);
        if (stale != null && stale.changed() > 0) {
            staleLeaseReclaimed.increment(stale.changed());
        }
    }

    /**
     * Runs one phase in isolation so a database or logic failure cannot starve the
     * other sweep responsibilities.
     */
    private SweepSummary runPhase(SweepPhase phase, Supplier<SweepSummary> sweep) {
        Timer.Sample sample = Timer.start(meterRegistry);
        try {
            SweepSummary summary = sweep.get();
            sample.stop(sweepTimers.get(phase));
            return summary;
        } catch (RuntimeException e) {
            sample.stop(sweepTimers.get(phase));
            sweepErrors.get(phase).increment();
            log.error("Scheduler sweep phase {} failed", phase, e);
            return null;
        }
    }

    @PreDestroy
    public void shutdown() {
        running.set(false);
        // Release before Spring destroys the JDBC pool so failover is immediate.
        leaderElection.release();
    }
}
