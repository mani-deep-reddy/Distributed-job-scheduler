package com.distributedjobscheduler.application.service;

import com.distributedjobscheduler.application.command.CreateJobCommand;
import com.distributedjobscheduler.application.exception.IdempotencyConflictException;
import com.distributedjobscheduler.application.exception.InvalidJobRequestException;
import com.distributedjobscheduler.application.result.JobCreationResult;
import com.distributedjobscheduler.application.support.Actor;
import com.distributedjobscheduler.application.support.IdempotencyKeys;
import com.distributedjobscheduler.domain.model.Job;
import com.distributedjobscheduler.domain.model.JobRun;
import com.distributedjobscheduler.domain.policy.JobStatus;
import com.distributedjobscheduler.domain.policy.ScheduleType;
import com.distributedjobscheduler.infrastructure.persistence.JobDependencyRepository;
import com.distributedjobscheduler.infrastructure.persistence.JobRepository;
import com.distributedjobscheduler.infrastructure.persistence.JobRunRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transactional job ingestion.
 *
 * <p>Idempotency is scoped by {@code (owner_id, idempotency_key)}: a transaction-
 * scoped advisory lock serializes concurrent retries, then an existing row is
 * replayed or a new job + edges + initial run are committed together.
 */
@Service
public class JobIngestionService {

    private final JobRequestValidator validator;
    private final JobRepository jobRepository;
    private final JobDependencyRepository dependencyRepository;
    private final JobRunRepository runRepository;
    private final Clock clock;
    private final Counter replays;
    private final Counter conflicts;

    public JobIngestionService(
            JobRequestValidator validator,
            JobRepository jobRepository,
            JobDependencyRepository dependencyRepository,
            JobRunRepository runRepository,
            Clock clock,
            MeterRegistry meterRegistry) {
        this.validator = validator;
        this.jobRepository = jobRepository;
        this.dependencyRepository = dependencyRepository;
        this.runRepository = runRepository;
        this.clock = clock;
        this.replays = Counter.builder("api.idempotency.replays")
                .description("POST /jobs requests served from an existing idempotent job")
                .register(meterRegistry);
        this.conflicts = Counter.builder("api.idempotency.conflicts")
                .description("POST /jobs requests rejected for idempotency conflicts")
                .register(meterRegistry);
    }

    @Transactional
    public JobCreationResult create(
            CreateJobCommand command,
            Actor actor,
            String idempotencyKey) {

        // Validate before taking a database lock so malformed requests fail fast
        // and never block another caller holding the same idempotency key.
        validateIdempotencyKey(idempotencyKey);
        ValidatedJobRequest validated = validator.validate(command);

        // Transaction-scoped lock: false means another request for the same key is
        // still in flight; the lock is released automatically on commit/rollback.
        String lockKey = IdempotencyKeys.lockKey(actor.ownerId(), idempotencyKey);
        if (!jobRepository.tryAcquireIdempotencyLock(lockKey)) {
            conflicts.increment();
            throw new IdempotencyConflictException(
                    "A request with this Idempotency-Key is currently in progress");
        }

        // A replay must return the originally stored job/edges, not recreate rows;
        // a different body under the same key is a contract conflict.
        Optional<Job> existing = jobRepository.findByOwnerAndIdempotencyKey(
                actor.ownerId(), idempotencyKey);
        if (existing.isPresent()) {
            Job job = existing.get();
            List<UUID> storedDependencies = dependencyRepository.findDependsOn(job.id());
            if (!matches(job, storedDependencies, validated, command)) {
                conflicts.increment();
                throw new IdempotencyConflictException(
                        "Idempotency-Key was already used with a different request body");
            }
            replays.increment();
            return new JobCreationResult(job, storedDependencies, true);
        }

        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        UUID jobId = UUID.randomUUID();
        Job job = new Job(
                jobId,
                actor.ownerId(),
                idempotencyKey,
                validated.jobType(),
                validated.payload(),
                validated.scheduleType(),
                validated.scheduledFor(),
                validated.cronExpression(),
                validated.priority(),
                validated.retryPolicy(),
                JobStatus.ACTIVE,
                null,
                null,
                now,
                now);

        jobRepository.insert(job);
        dependencyRepository.insertAll(jobId, validated.dependsOn(), now);

        // ONE_OFF gets its first run immediately. CRON ticks are materialized later
        // by the scheduler under UNIQUE(job_id, scheduled_for).
        if (validated.scheduleType() == ScheduleType.ONE_OFF) {
            JobRun initialRun = JobRun.initial(
                    UUID.randomUUID(),
                    jobId,
                    validated.scheduledFor(),
                    !validated.dependsOn().isEmpty(),
                    now);
            runRepository.insert(initialRun);
        }

        return new JobCreationResult(job, validated.dependsOn(), false);
    }

    private void validateIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new InvalidJobRequestException(
                    "INVALID_IDEMPOTENCY_KEY", "Idempotency-Key must not be blank");
        }
        if (idempotencyKey.length() > 128) {
            throw new InvalidJobRequestException(
                    "INVALID_IDEMPOTENCY_KEY",
                    "Idempotency-Key must be at most 128 characters");
        }
    }

    private boolean matches(
            Job job,
            List<UUID> storedDependencies,
            ValidatedJobRequest request,
            CreateJobCommand command) {

        // Compare the canonical fields that define the job. Dependencies are
        // order-insensitive because the API accepts a set-like list.
        if (!job.jobType().equals(request.jobType())) {
            return false;
        }
        if (!job.payload().equals(request.payload())) {
            return false;
        }
        if (job.scheduleType() != request.scheduleType()) {
            return false;
        }
        if (job.priority() != request.priority()) {
            return false;
        }
        if (!Objects.equals(job.cronExpression(), request.cronExpression())) {
            return false;
        }
        if (!job.retryPolicy().equals(request.retryPolicy())) {
            return false;
        }
        if (command.runAt() != null && !Objects.equals(job.scheduledFor(), request.scheduledFor())) {
            return false;
        }
        return new HashSet<>(storedDependencies).equals(new HashSet<>(request.dependsOn()));
    }
}
