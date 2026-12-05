package com.distributedjobscheduler.application.result;

import com.distributedjobscheduler.domain.model.Job;
import java.util.List;
import java.util.UUID;

public record JobWithDependencies(Job job, List<UUID> dependsOn) {

    public JobWithDependencies {
        dependsOn = List.copyOf(dependsOn);
    }
}
