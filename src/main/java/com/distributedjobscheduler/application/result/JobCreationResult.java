package com.distributedjobscheduler.application.result;

import com.distributedjobscheduler.domain.model.Job;
import java.util.List;
import java.util.UUID;

/**
 * Result of an ingestion call.
 *
 * <p>{@code replayed} distinguishes a fresh insert from an idempotent replay so the
 * API can return the stored representation without duplicating rows.
 */
public record JobCreationResult(
        Job job,
        List<UUID> dependsOn,
        boolean replayed) {

    public JobCreationResult {
        dependsOn = List.copyOf(dependsOn);
    }

    public boolean acceptedAsynchronously() {
        // CRON definitions and DAG jobs need later scheduler work (ticks, DAG
        // validation, dependency promotion), so their creation is only accepted.
        return job.isCron() || !dependsOn.isEmpty();
    }
}
