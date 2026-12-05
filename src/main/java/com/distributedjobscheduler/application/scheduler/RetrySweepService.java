package com.distributedjobscheduler.application.scheduler;

import com.distributedjobscheduler.infrastructure.persistence.JobRunRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Service;

/**
 * Promotes retry waits whose backoff has elapsed back into the claimable queue.
 *
 * <p>The worker already incremented {@code attempt} when the failed attempt was
 * claimed; promotion only changes readiness and must not touch retry budget.
 */
@Service
public class RetrySweepService {

    private final JobRunRepository runRepository;
    private final Clock clock;

    public RetrySweepService(JobRunRepository runRepository, Clock clock) {
        this.runRepository = runRepository;
        this.clock = clock;
    }

    public SweepSummary sweep() {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        int promoted = runRepository.promoteDueRetryRuns(now);
        return new SweepSummary(promoted, promoted);
    }
}
