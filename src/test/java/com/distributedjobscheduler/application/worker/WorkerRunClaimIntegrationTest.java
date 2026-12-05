package com.distributedjobscheduler.application.worker;

import com.distributedjobscheduler.domain.model.ClaimedRun;
import com.distributedjobscheduler.infrastructure.persistence.WorkerRunRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import static org.assertj.core.api.Assertions.assertThat;

class WorkerRunClaimIntegrationTest extends AbstractWorkerIntegrationTest {

    private static final Duration LEASE = Duration.ofSeconds(30);
    private static final Duration MEDIUM_STARVE = Duration.ofSeconds(30);
    private static final Duration LOW_STARVE = Duration.ofSeconds(60);

    @Autowired
    private WorkerRunRepository runRepository;

    @Test
    void highPriorityIsClaimedBeforeMediumAndLow() {
        UUID highRun = insertPendingRun(insertJob("HIGH"), NOW.minusSeconds(5));
        UUID mediumRun = insertPendingRun(insertJob("MEDIUM"), NOW.minusSeconds(5));
        UUID lowRun = insertPendingRun(insertJob("LOW"), NOW.minusSeconds(5));

        assertThat(claimOne("worker-a").run().id()).isEqualTo(highRun);
        assertThat(claimOne("worker-a").run().id()).isEqualTo(mediumRun);
        assertThat(claimOne("worker-a").run().id()).isEqualTo(lowRun);
    }

    @Test
    void agedLowRunJumpsFreshMedium() {
        UUID lowRun = insertPendingRun(insertJob("LOW"), NOW.minusSeconds(120));
        insertPendingRun(insertJob("MEDIUM"), NOW.minusSeconds(10));

        assertThat(claimOne("worker-a").run().id()).isEqualTo(lowRun);
    }

    @Test
    void agedMediumRunJumpsFreshHigh() {
        UUID mediumRun = insertPendingRun(insertJob("MEDIUM"), NOW.minusSeconds(60));
        insertPendingRun(insertJob("HIGH"), NOW.minusSeconds(5));

        assertThat(claimOne("worker-a").run().id()).isEqualTo(mediumRun);
    }

    @Test
    void claimCommitsOwnershipAndLeaseFields() {
        UUID runId = insertPendingRun(insertJob("HIGH"), NOW.minusSeconds(5));

        ClaimedRun claimed = claimOne("worker-a");

        assertThat(claimed.run().id()).isEqualTo(runId);
        assertThat(claimed.run().attempt()).isEqualTo(1);
        assertThat(claimed.run().claimedByInstance()).isEqualTo("worker-a");
        assertThat(claimed.run().startedAt()).isEqualTo(NOW);
        assertThat(claimed.run().leaseExpiresAt()).isEqualTo(NOW.plus(LEASE));

        Map<String, Object> row = runRow(runId);
        assertThat(row.get("status")).isEqualTo("RUNNING");
        assertThat(row.get("attempt")).isEqualTo(1);
        assertThat(row.get("claimed_by_instance")).isEqualTo("worker-a");
        assertThat(((java.sql.Timestamp) row.get("heartbeat_at")).toInstant()).isEqualTo(NOW);
    }

    @Test
    void doesNotClaimFuturePausedOrNonPendingRuns() {
        insertPendingRun(insertJob("HIGH"), NOW.plusSeconds(60));

        UUID pausedJob = insertJob("HIGH", "PAUSED");
        insertPendingRun(pausedJob, NOW.minusSeconds(5));

        UUID retryJob = insertJob("HIGH");
        insertRun(retryJob, NOW.minusSeconds(5), NOW.minusSeconds(5),
                "RETRY_WAIT", 1, null, null, null);

        UUID waitingJob = insertJob("HIGH");
        insertRun(waitingJob, NOW.minusSeconds(5), NOW.minusSeconds(5),
                "WAITING_DEPS", 0, null, null, null);

        assertThat(claim(10, "worker-a")).isEmpty();
    }

    @Test
    void concurrentClaimersNeverDoubleClaim() throws Exception {
        UUID jobId = insertJob("MEDIUM");
        int total = 60;
        Set<UUID> expected = new HashSet<>();
        for (int i = 0; i < total; i++) {
            Instant at = NOW.minusSeconds(i + 1L);
            expected.add(insertRun(jobId, at, at, "PENDING", 0, null, null, null));
        }

        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<List<UUID>>> futures = new ArrayList<>();
        try {
            for (int worker = 0; worker < 8; worker++) {
                String workerId = "worker-" + worker;
                futures.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    List<UUID> claimed = new ArrayList<>();
                    while (true) {
                        List<ClaimedRun> batch = runRepository.claimBatch(
                                workerId, 5, LEASE, NOW, MEDIUM_STARVE, LOW_STARVE);
                        if (batch.isEmpty()) {
                            break;
                        }
                        batch.forEach(run -> claimed.add(run.run().id()));
                    }
                    return claimed;
                }));
            }
            start.countDown();

            Set<UUID> allClaimed = new HashSet<>();
            for (Future<List<UUID>> future : futures) {
                for (UUID runId : future.get(30, TimeUnit.SECONDS)) {
                    assertThat(allClaimed.add(runId))
                            .as("run %s must be claimed by exactly one worker", runId)
                            .isTrue();
                }
            }

            assertThat(allClaimed).containsExactlyInAnyOrderElementsOf(expected);
            Integer running = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM job_runs WHERE status = 'RUNNING' AND attempt = 1",
                    Integer.class);
            assertThat(running).isEqualTo(total);
        } finally {
            pool.shutdownNow();
        }
    }

    private UUID insertJob(String priority) {
        return insertJob(priority, "ACTIVE");
    }

    private UUID insertJob(String priority, String status) {
        return insertOneOffJob("NO_OP", "{}", priority, 3, 1_000L, 30_000L, status);
    }

    private ClaimedRun claimOne(String workerId) {
        List<ClaimedRun> claimed = claim(1, workerId);
        assertThat(claimed).hasSize(1);
        return claimed.get(0);
    }

    private List<ClaimedRun> claim(int batchSize, String workerId) {
        return runRepository.claimBatch(
                workerId, batchSize, LEASE, NOW, MEDIUM_STARVE, LOW_STARVE);
    }
}
