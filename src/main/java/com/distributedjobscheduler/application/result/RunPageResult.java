package com.distributedjobscheduler.application.result;

import java.util.List;

/**
 * One cursor page of runs, with {@code hasMore} derived from a limit+1 fetch.
 */
public record RunPageResult(
        List<RunWithJob> items,
        String nextCursor,
        boolean hasMore) {

    public RunPageResult {
        items = List.copyOf(items);
    }
}
