package com.distributedjobscheduler.application.support;

/**
 * Builds PostgreSQL advisory-lock keys for idempotent ingestion.
 *
 * <p>The key is scoped by {@code (owner_id, idempotency_key)}. A length prefix
 * plus a unit separator avoids delimiter collisions; NUL is avoided because
 * PostgreSQL text values reject {@code 0x00}.
 */
public final class IdempotencyKeys {

    private IdempotencyKeys() {
    }

    public static String lockKey(String ownerId, String idempotencyKey) {
        return ownerId.length() + ":" + ownerId + '\u001f' + idempotencyKey;
    }
}
