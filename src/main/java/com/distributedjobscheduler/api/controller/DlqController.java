package com.distributedjobscheduler.api.controller;

import com.distributedjobscheduler.api.dto.RetryRunResponse;
import com.distributedjobscheduler.api.dto.RunPageResponse;
import com.distributedjobscheduler.api.mapper.RunApiMapper;
import com.distributedjobscheduler.application.result.RunPageResult;
import com.distributedjobscheduler.application.result.RunReplayResult;
import com.distributedjobscheduler.application.service.DlqReplayService;
import com.distributedjobscheduler.application.service.RunQueryService;
import com.distributedjobscheduler.application.support.Actor;
import com.distributedjobscheduler.application.support.RunCursor;
import com.distributedjobscheduler.application.support.RunCursorCodec;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Dead-letter queue inspection and replay.
 *
 * <p>{@code GET /dlq} is the global owner-scoped FAILED feed; the same runs are
 * also available per job through {@code GET /jobs/{id}/runs?status=FAILED}.
 */
@RestController
@RequestMapping("/dlq")
public class DlqController {

    private final RunQueryService queryService;
    private final DlqReplayService replayService;
    private final RunApiMapper mapper;
    private final ActorResolver actorResolver;

    public DlqController(
            RunQueryService queryService,
            DlqReplayService replayService,
            RunApiMapper mapper,
            ActorResolver actorResolver) {
        this.queryService = queryService;
        this.replayService = replayService;
        this.mapper = mapper;
        this.actorResolver = actorResolver;
    }

    @GetMapping
    public RunPageResponse list(
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "" + PageLimits.DEFAULT) int limit,
            Authentication authentication) {

        PageLimits.requireValid(limit);
        Actor actor = actorResolver.resolve(authentication);
        RunCursor decodedCursor = cursor == null || cursor.isBlank()
                ? null
                : RunCursorCodec.decode(cursor);
        RunPageResult result = queryService.listDlq(actor, decodedCursor, limit);
        return mapper.toResponse(result);
    }

    @PostMapping("/{runId}/retry")
    public RetryRunResponse retry(
            @PathVariable UUID runId,
            Authentication authentication) {

        RunReplayResult result = replayService.replay(
                runId, actorResolver.resolve(authentication));
        return mapper.toResponse(result);
    }
}
