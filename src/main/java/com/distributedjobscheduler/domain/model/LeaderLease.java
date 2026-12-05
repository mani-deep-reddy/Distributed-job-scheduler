package com.distributedjobscheduler.domain.model;

import java.time.Instant;
import java.util.Objects;

/**
 * Current ownership state of the singleton coordinator lease.
 *
 * <p>{@code fencingToken} is monotonic across acquisitions and renewals so a
 * delayed write from an old leader can be distinguished from the current owner.
 */
public record LeaderLease(
        String leaseName,
        String leaderInstanceId,
        Instant leaseExpiresAt,
        long fencingToken,
        Instant updatedAt) {

    public LeaderLease {
        Objects.requireNonNull(leaseName, "leaseName must not be null");
        Objects.requireNonNull(leaderInstanceId, "leaderInstanceId must not be null");
        Objects.requireNonNull(leaseExpiresAt, "leaseExpiresAt must not be null");
        Objects.requireNonNull(updatedAt, "updatedAt must not be null");
        if (fencingToken < 1) {
            throw new IllegalArgumentException("fencingToken must be >= 1");
        }
    }
}
