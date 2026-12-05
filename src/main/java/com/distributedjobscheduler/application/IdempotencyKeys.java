package com.distributedjobscheduler.application;

public final class IdempotencyKeys {

    private IdempotencyKeys() {
    }

    public static String lockKey(String ownerId, String idempotencyKey) {
        return ownerId.length() + ":" + ownerId + '\u001f' + idempotencyKey;
    }
}
