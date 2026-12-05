package com.distributedjobscheduler.application;

import com.distributedjobscheduler.domain.Job;

import java.util.List;
import java.util.UUID;

public record JobWithDependencies(Job job, List<UUID> dependsOn) {

    public JobWithDependencies {
        dependsOn = List.copyOf(dependsOn);
    }
}
