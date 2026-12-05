package com.distributedjobscheduler.application.exception;

import java.util.List;
import java.util.UUID;

public class CancelConflictException extends RuntimeException {

    private final List<UUID> upstreamJobIds;

    public CancelConflictException(List<UUID> upstreamJobIds) {
        super("cascade=true is required to cancel unstarted upstream dependencies");
        this.upstreamJobIds = List.copyOf(upstreamJobIds);
    }

    public List<UUID> upstreamJobIds() {
        return upstreamJobIds;
    }
}
