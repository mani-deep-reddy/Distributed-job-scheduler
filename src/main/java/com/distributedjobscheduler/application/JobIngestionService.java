package com.distributedjobscheduler.application;

import com.distributedjobscheduler.domain.Job;
import com.distributedjobscheduler.domain.JobRun;
import com.distributedjobscheduler.domain.JobStatus;
import com.distributedjobscheduler.domain.ScheduleType;
import com.distributedjobscheduler.infrastructure.persistence.JobDependencyRepository;
import com.distributedjobscheduler.infrastructure.persistence.JobRepository;
import com.distributedjobscheduler.infrastructure.persistence.JobRunRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Service
public class JobIngestionService {

    private final JobRequestValidator validator;
    private final JobRepository jobRepository;
    private final JobDependencyRepository dependencyRepository;
    private final JobRunRepository runRepository;
    private final Clock clock;

    public JobIngestionService(
            JobRequestValidator validator,
            JobRepository jobRepository,
            JobDependencyRepository dependencyRepository,
            JobRunRepository runRepository,
            Clock clock) {
        this.validator = validator;
        this.jobRepository = jobRepository;
        this.dependencyRepository = dependencyRepository;
        this.runRepository = runRepository;
        this.clock = clock;
    }

    @Transactional
    public JobCreationResult create(
            CreateJobCommand command,
            Actor actor,
            String idempotencyKey) {

        validateIdempotencyKey(idempotencyKey);
        ValidatedJobRequest validated = validator.validate(command);

        String lockKey = IdempotencyKeys.lockKey(actor.ownerId(), idempotencyKey);
        if (!jobRepository.tryAcquireIdempotencyLock(lockKey)) {
            throw new IdempotencyConflictException(
                    "A request with this Idempotency-Key is currently in progress");
        }

        Optional<Job> existing = jobRepository.findByOwnerAndIdempotencyKey(
                actor.ownerId(), idempotencyKey);
        if (existing.isPresent()) {
            Job job = existing.get();
            List<UUID> storedDependencies = dependencyRepository.findDependsOn(job.id());
            if (!matches(job, storedDependencies, validated, command)) {
                throw new IdempotencyConflictException(
                        "Idempotency-Key was already used with a different request body");
            }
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
