package com.distributedjobscheduler.api.dto;

import java.util.List;

/**
 * One cursor page of runs. {@code hasMore} is derived from a limit+1 fetch.
 */
public record RunPageResponse(
        List<RunResponse> items,
        String nextCursor,
        boolean hasMore) {
}
