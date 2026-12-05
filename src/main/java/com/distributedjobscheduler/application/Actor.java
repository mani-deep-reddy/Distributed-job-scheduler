package com.distributedjobscheduler.application;

import java.util.Objects;

public record Actor(String ownerId, boolean admin) {

    public Actor {
        Objects.requireNonNull(ownerId, "ownerId must not be null");
        if (ownerId.isBlank()) {
            throw new IllegalArgumentException("ownerId must not be blank");
        }
    }
}
