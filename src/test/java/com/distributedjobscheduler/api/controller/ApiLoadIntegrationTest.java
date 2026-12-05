package com.distributedjobscheduler.api.controller;

import com.distributedjobscheduler.application.command.CreateJobCommand;
import com.distributedjobscheduler.application.service.JobSubmissionService;
import com.distributedjobscheduler.application.support.Actor;
import com.distributedjobscheduler.application.worker.WorkerTestClockConfig;
import com.distributedjobscheduler.domain.model.ClaimedRun;
import com.distributedjobscheduler.domain.policy.JobStatus;
import com.distributedjobscheduler.domain.policy.Priority;
import com.distributedjobscheduler.domain.policy.ScheduleType;
import com.distributedjobscheduler.infrastructure.persistence.JobRepository;
import com.distributedjobscheduler.infrastructure.persistence.WorkerRunRepository;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Repeatable local load/concurrency check for the ingestion and execution path.
 *
 * <p>Burst-ingests one-off jobs, then hammers the {@code SKIP LOCKED} claim query
 * from several worker identities and commits fenced successes. The assertions are
 * the v1 safety invariants: no duplicate claims, no double attempts, and no leaked
 * leases or claimed instances after completion.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(WorkerTestClockConfig.class)
class ApiLoadIntegrationTest extends ApiIntegrationTestSupport {

    private static final Instant NOW = WorkerTestClockConfig.FIXED_NOW;
    private static final int JOBS = 120;
    private static final int INGEST_THREADS = 12;
    private static final int WORKERS = 8;
    private static final Duration LEASE = Duration.ofSeconds(30);

    @Autowired
    private JobSubmissionService submissionService;

    @Autowired
    private WorkerRunRepository workerRunRepository;

    @Autowired
    private JobRepository jobRepository;

    @Test
    void burstIngestionAndConcurrentWorkersLeaveNoDuplicatesOrLeakedLeases() throws Exception {
        Actor actor = new Actor("load-owner", false);
        ExecutorService ingestPool = Executors.newFixedThreadPool(INGEST_THREADS);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<UUID>> ingestFutures = new ArrayList<>();
        try {
            for (int i = 0; i < JOBS; i++) {
                int sequence = i;
                ingestFutures.add(ingestPool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return submissionService.create(
                            command(sequence), actor, "load-key-" + sequence).job().id();
                }));
            }
            start.countDown();
            Set<UUID> jobIds = ConcurrentHashMap.newKeySet();
            for (Future<UUID> future : ingestFutures) {
                assertThat(jobIds.add(future.get(30, TimeUnit.SECONDS))).isTrue();
            }
            assertThat(jobIds).hasSize(JOBS);
        } finally {
            ingestPool.shutdownNow();
        }

        assertThat(count("SELECT COUNT(*) FROM jobs")).isEqualTo(JOBS);
        assertThat(count("SELECT COUNT(*) FROM job_runs")).isEqualTo(JOBS);

        ConcurrentLinkedQueue<ClaimedRun> claimedRuns = new ConcurrentLinkedQueue<>();
        Set<UUID> seen = ConcurrentHashMap.newKeySet();
        ExecutorService claimPool = Executors.newFixedThreadPool(WORKERS);
        CountDownLatch claimStart = new CountDownLatch(1);
        List<Future<Integer>> claimFutures = new ArrayList<>();
        try {
            for (int worker = 0; worker < WORKERS; worker++) {
                String workerId = "load-worker-" + worker;
                claimFutures.add(claimPool.submit(() -> {
                    claimStart.await(5, TimeUnit.SECONDS);
                    int claimed = 0;
                    while (true) {
                        List<ClaimedRun> batch = workerRunRepository.claimBatch(
                                workerId, 5, LEASE, NOW,
                                Duration.ofSeconds(30), Duration.ofSeconds(60));
                        if (batch.isEmpty()) {
                            return claimed;
                        }
                        for (ClaimedRun run : batch) {
                            assertThat(seen.add(run.run().id()))
                                    .as("run %s must be claimed exactly once", run.run().id())
                                    .isTrue();
                            claimedRuns.add(run);
                        }
                        claimed += batch.size();
                    }
                }));
            }
            claimStart.countDown();
            int totalClaimed = 0;
            for (Future<Integer> future : claimFutures) {
                totalClaimed += future.get(30, TimeUnit.SECONDS);
            }
            assertThat(totalClaimed).isEqualTo(JOBS);
        } finally {
            claimPool.shutdownNow();
        }

        assertThat(claimedRuns).hasSize(JOBS);
        // Every claim committed RUNNING + a lease + attempt=1 before handlers ran.
        assertThat(count("""
                SELECT COUNT(*) FROM job_runs
                WHERE status = 'RUNNING' AND attempt = 1 AND lease_expires_at IS NOT NULL
                """)).isEqualTo(JOBS);

        ExecutorService outcomePool = Executors.newFixedThreadPool(WORKERS);
        List<Future<Boolean>> outcomeFutures = new ArrayList<>();
        try {
            for (ClaimedRun run : claimedRuns) {
                outcomeFutures.add(outcomePool.submit(() -> workerRunRepository.markSucceeded(
                        run.run().id(),
                        run.run().claimedByInstance(),
                        NOW,
                        0L,
                        successSummary(),
                        NOW)));
            }
            for (Future<Boolean> future : outcomeFutures) {
                assertThat(future.get(30, TimeUnit.SECONDS)).isTrue();
            }
        } finally {
            outcomePool.shutdownNow();
        }

        for (ClaimedRun run : claimedRuns) {
            jobRepository.updateStatus(
                    run.run().jobId(), JobStatus.ACTIVE, JobStatus.COMPLETED, NOW);
        }

        assertThat(count("SELECT COUNT(*) FROM job_runs WHERE status = 'SUCCEEDED'"))
                .isEqualTo(JOBS);
        assertThat(count("SELECT COUNT(*) FROM jobs WHERE status = 'COMPLETED'"))
                .isEqualTo(JOBS);
        assertThat(count("""
                SELECT COUNT(*) FROM job_runs
                WHERE claimed_by_instance IS NOT NULL OR lease_expires_at IS NOT NULL
                """)).isZero();
        assertThat(count("SELECT COUNT(*) FROM job_runs WHERE status = 'RUNNING'")).isZero();
    }

    private CreateJobCommand command(int sequence) {
        Priority priority = Priority.values()[sequence % Priority.values().length];
        return new CreateJobCommand(
                "NO_OP",
                successSummary(),
                ScheduleType.ONE_OFF,
                NOW.minusSeconds(1),
                null,
                priority,
                List.of(),
                0,
                1_000L,
                30_000L);
    }

    private ObjectNode successSummary() {
        return objectMapper.createObjectNode().put("status", "ok");
    }

    private int count(String sql) {
        Integer value = jdbc.queryForObject(sql, Integer.class);
        return value == null ? 0 : value;
    }
}
