package com.distributedjobscheduler.infrastructure.persistence;

import com.distributedjobscheduler.domain.policy.Priority;

/**
 * Snapshot of one priority tier's pending queue for Micrometer gauges.
 */
public record PendingQueueSnapshot(
        Priority priority,
        long pendingCount,
        double oldestAgeSeconds) {
}
