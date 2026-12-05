package com.distributedjobscheduler.application.scheduler;

import com.distributedjobscheduler.domain.model.CronSchedule;
import com.distributedjobscheduler.infrastructure.config.SchedulerProperties;
import com.distributedjobscheduler.infrastructure.persistence.JobRepository;
import com.distributedjobscheduler.infrastructure.persistence.JobRunRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;

/**
 * Materializes every due cron tick up to the sweep time.
 *
 * <p>The anchor is persisted in {@code job_runs}; each sweep resumes after the last
 * materialized tick, so a catch-up cap delays work but never skips ticks.
 */
@Service
public class CronSweepService {

    private static final Logger log = LoggerFactory.getLogger(CronSweepService.class);
    private static final ZoneOffset UTC = ZoneOffset.UTC;

    private final JobRepository jobRepository;
    private final JobRunRepository runRepository;
    private final SchedulerProperties properties;
    private final Clock clock;

    public CronSweepService(
            JobRepository jobRepository,
            JobRunRepository runRepository,
            SchedulerProperties properties,
            Clock clock) {
        this.jobRepository = jobRepository;
        this.runRepository = runRepository;
        this.properties = properties;
        this.clock = clock;
    }

    public SweepSummary sweep() {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        List<CronSchedule> schedules = jobRepository.findActiveCronSchedules();

        int inserted = 0;
        for (CronSchedule schedule : schedules) {
            inserted += materialize(schedule, now);
        }
        return new SweepSummary(schedules.size(), inserted);
    }

    private int materialize(CronSchedule schedule, Instant now) {
        CronExpression expression;
        try {
            expression = CronExpression.parse(schedule.cronExpression());
        } catch (IllegalArgumentException e) {
            // Ingestion validates cron syntax; a bad row here means external data
            // corruption, so skip it instead of blocking every other schedule.
            log.warn("Skipping cron job {} with invalid expression '{}'",
                    schedule.jobId(), schedule.cronExpression(), e);
            return 0;
        }

        int maxTicks = properties.sweep().cron().maxCatchupTicks();
        ZonedDateTime cursor = schedule.anchorAt().atZone(UTC);
        ZonedDateTime next = expression.next(cursor);
        int inserted = 0;
        int attempts = 0;

        while (next != null && !next.toInstant().isAfter(now) && attempts < maxTicks) {
            // UNIQUE(job_id, scheduled_for) + ON CONFLICT makes leader handoffs and
            // duplicate sweeps idempotent at the tick level.
            if (runRepository.insertCronTickIfAbsent(schedule.jobId(), next.toInstant(), now)) {
                inserted++;
            }
            cursor = next;
            next = expression.next(cursor);
            attempts++;
        }

        if (next != null && !next.toInstant().isAfter(now)) {
            // The cap is a safety valve for long outages; the next sweep resumes
            // from the last inserted tick rather than jumping ahead.
            log.warn("Cron catch-up cap reached for job {}; remaining ticks continue next sweep",
                    schedule.jobId());
        }
        return inserted;
    }
}
