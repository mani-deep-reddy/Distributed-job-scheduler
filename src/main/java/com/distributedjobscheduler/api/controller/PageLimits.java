package com.distributedjobscheduler.api.controller;

import com.distributedjobscheduler.application.exception.InvalidJobRequestException;

/**
 * Shared page-size guard for cursor feeds.
 *
 * <p>A bounded limit prevents a caller from forcing an unbounded scan through the
 * runs/DLQ keyset queries. Error codes match the existing job listing contract.
 */
final class PageLimits {

    static final int DEFAULT = 20;
    static final int MAX = 100;

    private PageLimits() {
    }

    static void requireValid(int limit) {
        if (limit < 1 || limit > MAX) {
            throw new InvalidJobRequestException(
                    "INVALID_LIMIT", "limit must be between 1 and " + MAX);
        }
    }
}
