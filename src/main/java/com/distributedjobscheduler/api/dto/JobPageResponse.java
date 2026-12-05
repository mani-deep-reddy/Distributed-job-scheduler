package com.distributedjobscheduler.api.dto;

import java.util.List;

public record JobPageResponse(
        List<JobResponse> items,
        String nextCursor,
        boolean hasMore) {
}
