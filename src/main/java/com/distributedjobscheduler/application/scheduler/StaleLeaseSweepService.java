package com.distributedjobscheduler.application.scheduler;

import com.distributedjobscheduler.infrastructure.persistence.JobRunRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Service;

/**
 * Reclaims runs whose worker lease expired without a completion commit.
 *
 * <p>Reclaiming decrements {@code attempt} for requeued runs so a crashed worker
 * does not consume a user retry. Runs that already exhausted their budget go to
 * the terminal DLQ state instead of looping forever.
 */
@Service
public class StaleLeaseSweepService {

    private final JobRunRepository runRepository;
    private final Clock clock;

    public StaleLeaseSweepService(JobRunRepository runRepository, Clock clock) {
        this.runRepository = runRepository;
        this.clock = clock;
    }

    public SweepSummary sweep() {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        int reclaimed = runRepository.sweepExpiredLeases(now);
        return new SweepSummary(reclaimed, reclaimed);
    }
}
