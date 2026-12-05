package com.distributedjobscheduler.application.result;

import java.util.List;

public record JobPageResult(
        List<JobWithDependencies> items,
        String nextCursor,
        boolean hasMore) {

    public JobPageResult {
        items = List.copyOf(items);
    }
}
