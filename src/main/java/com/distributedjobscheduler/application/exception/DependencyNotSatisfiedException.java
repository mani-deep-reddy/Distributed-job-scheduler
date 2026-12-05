package com.distributedjobscheduler.application.exception;

import java.util.List;
import java.util.UUID;

public class DependencyNotSatisfiedException extends RuntimeException {

    private final List<UUID> upstreamJobIds;

    public DependencyNotSatisfiedException(List<UUID> upstreamJobIds) {
        super("Upstream dependencies are not satisfied");
        this.upstreamJobIds = List.copyOf(upstreamJobIds);
    }

    public List<UUID> upstreamJobIds() {
        return upstreamJobIds;
    }
}
