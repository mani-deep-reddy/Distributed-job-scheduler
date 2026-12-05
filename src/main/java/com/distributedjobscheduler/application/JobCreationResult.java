package com.distributedjobscheduler.application;

import com.distributedjobscheduler.domain.Job;

import java.util.List;
import java.util.UUID;

public record JobCreationResult(
        Job job,
        List<UUID> dependsOn,
        boolean replayed) {

    public JobCreationResult {
        dependsOn = List.copyOf(dependsOn);
    }

    public boolean acceptedAsynchronously() {
        return job.isCron() || !dependsOn.isEmpty();
    }
}
