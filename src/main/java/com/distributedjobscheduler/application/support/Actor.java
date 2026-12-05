package com.distributedjobscheduler.application.support;

import java.util.Objects;

/**
 * Caller identity extracted from a verified JWT.
 *
 * <p>{@code ownerId} scopes every read/write; {@code admin} is the explicit
 * operator escape hatch for cross-tenant inspection.
 */
public record Actor(String ownerId, boolean admin) {

    public Actor {
        Objects.requireNonNull(ownerId, "ownerId must not be null");
        if (ownerId.isBlank()) {
            throw new IllegalArgumentException("ownerId must not be blank");
        }
    }
}
