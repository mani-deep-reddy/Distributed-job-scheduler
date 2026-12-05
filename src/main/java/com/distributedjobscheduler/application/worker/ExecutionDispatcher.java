package com.distributedjobscheduler.application.worker;

import com.distributedjobscheduler.application.worker.handler.JobExecutionContext;
import com.distributedjobscheduler.application.worker.handler.JobExecutionResult;
import com.distributedjobscheduler.application.worker.handler.JobHandlerRegistry;
import com.distributedjobscheduler.domain.model.ClaimedRun;
import com.distributedjobscheduler.domain.policy.JobFailureCode;
import com.distributedjobscheduler.infrastructure.config.WorkerProperties;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Runs claimed jobs on a bounded local pool and commits outcomes off-connection.
 *
 * <p>The platform pool is capped at {@code maxConcurrentRuns}. Handler execution
 * runs on a separate virtual-thread executor so a per-job timeout can interrupt
 * the handler without consuming one of the bounded dispatch threads. Outcome
 * persistence is delegated to {@link RunOutcomeService}, which opens only a short
 * transaction after handler code has finished.
 */
@Component
public class ExecutionDispatcher {

    private static final Logger log = LoggerFactory.getLogger(ExecutionDispatcher.class);

    private final JobHandlerRegistry handlerRegistry;
    private final RunOutcomeService outcomeService;
    private final LeaseHeartbeatManager heartbeatManager;
    private final WorkerProperties properties;
    private final WorkerInstanceId workerInstanceId;
    private final Clock clock;
    private final ThreadPoolExecutor workers;
    private final ExecutorService handlerExecutor;
    private final Semaphore slots;
    private final Map<UUID, Future<?>> activeTasks = new ConcurrentHashMap<>();
    private final AtomicBoolean acceptingWork = new AtomicBoolean(true);
    private final Timer executionTimer;

    public ExecutionDispatcher(
            JobHandlerRegistry handlerRegistry,
            RunOutcomeService outcomeService,
            LeaseHeartbeatManager heartbeatManager,
            WorkerProperties properties,
            WorkerInstanceId workerInstanceId,
            Clock clock,
            MeterRegistry meterRegistry) {
        this.handlerRegistry = handlerRegistry;
        this.outcomeService = outcomeService;
        this.heartbeatManager = heartbeatManager;
        this.properties = properties;
        this.workerInstanceId = workerInstanceId;
        this.clock = clock;
        this.slots = new Semaphore(properties.maxConcurrentRuns());
        this.workers = new ThreadPoolExecutor(
                properties.maxConcurrentRuns(),
                properties.maxConcurrentRuns(),
                0L,
                TimeUnit.MILLISECONDS,
                new SynchronousQueue<>(),
                workerThreadFactory(),
                new ThreadPoolExecutor.AbortPolicy());
        this.handlerExecutor = Executors.newVirtualThreadPerTaskExecutor();
        this.executionTimer = Timer.builder("job.runs.execution.duration")
                .description("Time spent executing and committing a claimed run")
                .register(meterRegistry);
    }

    public int availableSlots() {
        return slots.availablePermits();
    }

    public boolean isAcceptingWork() {
        return acceptingWork.get();
    }

    /**
     * Submits one claimed run. A false result means the run stays RUNNING until
     * the scheduler's stale-lease sweeper reclaims it; we never push it back to
     * PENDING directly because another worker could already have a newer attempt.
     */
    public boolean submit(ClaimedRun claimedRun) {
        UUID runId = claimedRun.run().id();
        if (!acceptingWork.get()) {
            log.warn("Not accepting run {} because the worker is draining", runId);
            return false;
        }
        if (!slots.tryAcquire()) {
            log.warn("No local capacity for run {}; leaving it to lease recovery", runId);
            return false;
        }

        FutureTask<Void> task = new FutureTask<>(() -> {
            execute(claimedRun);
            return null;
        });
        activeTasks.put(runId, task);
        heartbeatManager.register(runId, () -> cancelLostLease(runId, task));

        try {
            workers.execute(task);
            return true;
        } catch (RejectedExecutionException e) {
            activeTasks.remove(runId);
            heartbeatManager.unregister(runId);
            slots.release();
            log.error("Worker executor rejected run {}; leaving it to lease recovery", runId);
            return false;
        }
    }

    /**
     * Stops new submissions and waits for in-flight handlers. Anything still
     * unfinished after the grace window is interrupted and left for the
     * scheduler's stale-lease recovery.
     */
    public void awaitTermination(Duration grace) {
        workers.shutdown();
        try {
            if (!workers.awaitTermination(grace.toMillis(), TimeUnit.MILLISECONDS)) {
                log.warn("Worker drain grace elapsed; interrupting {} in-flight run(s)", activeTasks.size());
                workers.shutdownNow();
            }
        } catch (InterruptedException e) {
            workers.shutdownNow();
            Thread.currentThread().interrupt();
        } finally {
            handlerExecutor.shutdownNow();
        }
    }

    public void beginShutdown() {
        acceptingWork.set(false);
    }

    @PreDestroy
    public void shutdownExecutors() {
        // Idempotent fallback for contexts where the coordinator did not drain
        // (for example tests with worker polling disabled).
        acceptingWork.set(false);
        workers.shutdownNow();
        handlerExecutor.shutdownNow();
    }

    private void execute(ClaimedRun claimedRun) {
        UUID runId = claimedRun.run().id();
        Timer.Sample sample = Timer.start();
        try {
            JobExecutionResult result = executeHandler(claimedRun);
            if (result != null && !outcomeService.commit(claimedRun, result)) {
                log.warn("Outcome rejected for run {} because the lease was reclaimed", runId);
            }
        } catch (RuntimeException e) {
            // An unexpected persistence/database failure is not a handler outcome.
            // Leave the lease in place so the stale-lease sweeper can recover it.
            log.error("Unexpected failure while processing run {}", runId, e);
        } finally {
            sample.stop(executionTimer);
            activeTasks.remove(runId);
            heartbeatManager.unregister(runId);
            slots.release();
        }
    }

    private JobExecutionResult executeHandler(ClaimedRun claimedRun) {
        UUID runId = claimedRun.run().id();
        Instant startedAt = claimedRun.run().startedAt() == null
                ? clock.instant()
                : claimedRun.run().startedAt();
        JobExecutionContext context = new JobExecutionContext(
                runId,
                claimedRun.run().jobId(),
                workerInstanceId,
                claimedRun.run().attempt(),
                startedAt);

        Future<JobExecutionResult> handlerFuture;
        try {
            handlerFuture = handlerExecutor.submit(
                    () -> handlerRegistry.execute(claimedRun, context));
        } catch (RejectedExecutionException e) {
            // Shutdown won the race; skip the outcome so the lease is recovered.
            return null;
        }

        try {
            JobExecutionResult result = handlerFuture.get(
                    claimedRun.retryPolicy().timeoutMs(),
                    TimeUnit.MILLISECONDS);
            return result == null
                    ? JobExecutionResult.failure(
                            JobFailureCode.HANDLER_FAILURE,
                            "Handler returned no result",
                            true)
                    : result;
        } catch (TimeoutException e) {
            handlerFuture.cancel(true);
            return JobExecutionResult.failure(
                    JobFailureCode.EXECUTION_TIMEOUT,
                    "Execution exceeded " + claimedRun.retryPolicy().timeoutMs() + " ms",
                    true);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            if (cause instanceof InterruptedException) {
                // The handler was interrupted because the lease was lost or the
                // worker is draining; do not persist a misleading failure.
                Thread.currentThread().interrupt();
                return null;
            }
            return JobExecutionResult.failure(
                    JobFailureCode.HANDLER_FAILURE,
                    describe(cause),
                    true);
        } catch (InterruptedException e) {
            handlerFuture.cancel(true);
            Thread.currentThread().interrupt();
            return null;
        }
    }

    private void cancelLostLease(UUID runId, Future<?> task) {
        log.warn("Cancelling local task for run {} after lease loss", runId);
        task.cancel(true);
    }

    private String describe(Throwable cause) {
        String message = cause.getMessage();
        String description = cause.getClass().getSimpleName();
        if (message != null && !message.isBlank()) {
            description += ": " + message;
        }
        return description.length() <= 500 ? description : description.substring(0, 500);
    }

    private ThreadFactory workerThreadFactory() {
        AtomicInteger sequence = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, "job-worker-" + sequence.incrementAndGet());
            thread.setDaemon(false);
            return thread;
        };
    }
}
