package com.distributedjobscheduler.application.scheduler;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import static org.assertj.core.api.Assertions.assertThat;

class DagSweepIntegrationTest extends AbstractSchedulerIntegrationTest {

    @Autowired
    private DagSweepService dagSweepService;

    @Test
    void missingParentInvalidatesJobAndRun() {
        UUID child = insertOneOffJob("owner-dag", "child", NOW.minusSeconds(60), "ACTIVE");
        UUID childRun = insertRun(child, NOW.minusSeconds(60), "WAITING_DEPS", 0);
        insertDependency(child, UUID.randomUUID());

        dagSweepService.sweep();

        assertThat(jobStatus(child)).isEqualTo("INVALID");
        assertThat(jobFailureCode(child)).isEqualTo("MISSING_DEPENDENCY");
        assertFailedRun(childRun, "MISSING_DEPENDENCY");
    }

    @Test
    void cronParentIsAnInvalidDependencyType() {
        UUID cronParent = insertCronJob(
                "owner-dag", "cron-parent", "*/5 * * * * *", "ACTIVE",
                NOW.minusSeconds(3600), NOW.minusSeconds(3600));
        UUID child = insertOneOffJob("owner-dag", "child-cron", NOW.minusSeconds(60), "ACTIVE");
        UUID childRun = insertRun(child, NOW.minusSeconds(60), "WAITING_DEPS", 0);
        insertDependency(child, cronParent);

        dagSweepService.sweep();

        assertThat(jobStatus(child)).isEqualTo("INVALID");
        assertThat(jobFailureCode(child)).isEqualTo("INVALID_DEPENDENCY_TYPE");
        assertFailedRun(childRun, "INVALID_DEPENDENCY_TYPE");
    }

    @Test
    void cycleNodesAndDownstreamWaitingRunsAreClassified() {
        UUID first = insertOneOffJob("owner-dag", "cycle-a", NOW.minusSeconds(60), "ACTIVE");
        UUID second = insertOneOffJob("owner-dag", "cycle-b", NOW.minusSeconds(60), "ACTIVE");
        UUID downstream = insertOneOffJob("owner-dag", "cycle-c", NOW.minusSeconds(60), "ACTIVE");

        insertDependency(first, second);
        insertDependency(second, first);
        insertDependency(downstream, first);

        UUID firstRun = insertRun(first, NOW.minusSeconds(60), "WAITING_DEPS", 0);
        UUID secondRun = insertRun(second, NOW.minusSeconds(60), "WAITING_DEPS", 0);
        UUID downstreamRun = insertRun(downstream, NOW.minusSeconds(60), "WAITING_DEPS", 0);

        dagSweepService.sweep();

        assertThat(jobStatus(first)).isEqualTo("INVALID");
        assertThat(jobFailureCode(first)).isEqualTo("CYCLE_DETECTED");
        assertThat(jobStatus(second)).isEqualTo("INVALID");
        assertThat(jobFailureCode(second)).isEqualTo("CYCLE_DETECTED");

        assertFailedRun(firstRun, "CYCLE_DETECTED");
        assertFailedRun(secondRun, "CYCLE_DETECTED");
        assertFailedRun(downstreamRun, "UPSTREAM_FAILED");
        assertThat(jobStatus(downstream)).isEqualTo("ACTIVE");
    }

    @Test
    void promotesWaitingRunWhenParentSucceededAndRunIsDue() {
        UUID parent = insertOneOffJob("owner-dag", "parent", NOW.minusSeconds(120), "COMPLETED");
        UUID child = insertOneOffJob("owner-dag", "child", NOW.minusSeconds(60), "ACTIVE");
        insertDependency(child, parent);
        UUID childRun = insertRun(child, NOW.minusSeconds(60), "WAITING_DEPS", 0);

        SweepSummary summary = dagSweepService.sweep();

        assertThat(summary.changed()).isEqualTo(1);
        Map<String, Object> row = runRow(childRun);
        assertThat(row.get("status")).isEqualTo("PENDING");
        assertThat(row.get("failure_code")).isNull();
        assertThat(row.get("retryable")).isEqualTo(true);
        assertThat(((java.sql.Timestamp) row.get("next_run_at")).toInstant()).isEqualTo(NOW);
    }

    @Test
    void parentSucceededRunUnblocksChildEvenWhenJobWasCancelledLater() {
        UUID parent = insertOneOffJob("owner-dag", "parent-cancelled", NOW.minusSeconds(120), "CANCELLED");
        insertRun(parent, NOW.minusSeconds(120), "SUCCEEDED", 1);

        UUID child = insertOneOffJob("owner-dag", "child-of-cancelled", NOW.minusSeconds(60), "ACTIVE");
        insertDependency(child, parent);
        UUID childRun = insertRun(child, NOW.minusSeconds(60), "WAITING_DEPS", 0);

        dagSweepService.sweep();

        assertThat(runRow(childRun).get("status")).isEqualTo("PENDING");
    }

    @Test
    void futureScheduledRunStaysWaitingEvenWhenParentsSucceeded() {
        UUID parent = insertOneOffJob("owner-dag", "parent-future", NOW.minusSeconds(120), "COMPLETED");
        UUID child = insertOneOffJob("owner-dag", "child-future", NOW.plusSeconds(3600), "ACTIVE");
        insertDependency(child, parent);
        UUID childRun = insertRun(child, NOW.plusSeconds(3600), "WAITING_DEPS", 0);

        dagSweepService.sweep();

        assertThat(runRow(childRun).get("status")).isEqualTo("WAITING_DEPS");
    }

    @Test
    void upstreamFailurePropagatesWithoutMarkingJobInvalid() {
        UUID parent = insertOneOffJob("owner-dag", "failing-parent", NOW.minusSeconds(120), "ACTIVE");
        insertRun(parent, NOW.minusSeconds(120), "FAILED", 1);

        UUID child = insertOneOffJob("owner-dag", "child-failing-parent", NOW.minusSeconds(60), "ACTIVE");
        insertDependency(child, parent);
        UUID childRun = insertRun(child, NOW.minusSeconds(60), "WAITING_DEPS", 0);

        dagSweepService.sweep();

        assertFailedRun(childRun, "UPSTREAM_FAILED");
        assertThat(jobStatus(child)).isEqualTo("ACTIVE");
    }

    @Test
    void upstreamCancellationPropagatesAsCancelledRun() {
        UUID parent = insertOneOffJob("owner-dag", "cancelled-parent", NOW.minusSeconds(120), "CANCELLED");
        UUID child = insertOneOffJob("owner-dag", "child-cancelled-parent", NOW.minusSeconds(60), "ACTIVE");
        insertDependency(child, parent);
        UUID childRun = insertRun(child, NOW.minusSeconds(60), "WAITING_DEPS", 0);

        dagSweepService.sweep();

        Map<String, Object> row = runRow(childRun);
        assertThat(row.get("status")).isEqualTo("CANCELLED");
        assertThat(row.get("failure_code")).isEqualTo("UPSTREAM_CANCELLED");
        assertThat(row.get("retryable")).isEqualTo(false);
        assertThat(jobStatus(child)).isEqualTo("ACTIVE");
    }

    private void assertFailedRun(UUID runId, String failureCode) {
        Map<String, Object> row = runRow(runId);
        assertThat(row.get("status")).isEqualTo("FAILED");
        assertThat(row.get("failure_code")).isEqualTo(failureCode);
        assertThat(row.get("retryable")).isEqualTo(false);
        assertThat((Instant) ((java.sql.Timestamp) row.get("finished_at")).toInstant())
                .isEqualTo(NOW);
    }
}
