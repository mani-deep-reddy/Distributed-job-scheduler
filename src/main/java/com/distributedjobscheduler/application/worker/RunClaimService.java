package com.distributedjobscheduler.application.worker;

import com.distributedjobscheduler.domain.model.ClaimedRun;
import com.distributedjobscheduler.infrastructure.config.WorkerProperties;
import com.distributedjobscheduler.infrastructure.persistence.WorkerRunRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Commits run ownership in a short transaction before any handler code runs.
 *
 * <p>The transaction boundary is deliberate: holding a HikariCP connection while
 * an external handler executes would let slow user code starve the connection
 * pool. Only the {@code SKIP LOCKED} claim and the RUNNING update are inside.
 */
@Service
public class RunClaimService {

    private final WorkerRunRepository runRepository;
    private final WorkerInstanceId workerInstanceId;
    private final WorkerProperties properties;
    private final Clock clock;
    private final Counter claimed;

    public RunClaimService(
            WorkerRunRepository runRepository,
            WorkerInstanceId workerInstanceId,
            WorkerProperties properties,
            Clock clock,
            MeterRegistry meterRegistry) {
        this.runRepository = runRepository;
        this.workerInstanceId = workerInstanceId;
        this.properties = properties;
        this.clock = clock;
        this.claimed = Counter.builder("job.runs.claimed")
                .description("Runs claimed by workers")
                .register(meterRegistry);
    }

    @Transactional
    public List<ClaimedRun> claimDueRuns(int capacity) {
        int batchSize = Math.min(capacity, properties.effectiveClaimBatchSize());
        if (batchSize <= 0) {
            return List.of();
        }
        List<ClaimedRun> claimedRuns = runRepository.claimBatch(
                workerInstanceId.value(),
                batchSize,
                properties.leaseDuration(),
                clock.instant(),
                properties.mediumStarvationThreshold(),
                properties.lowStarvationThreshold());
        if (!claimedRuns.isEmpty()) {
            claimed.increment(claimedRuns.size());
        }
        return claimedRuns;
    }
}
