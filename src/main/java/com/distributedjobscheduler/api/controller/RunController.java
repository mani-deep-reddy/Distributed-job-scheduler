package com.distributedjobscheduler.api.controller;

import com.distributedjobscheduler.api.dto.RetryRunResponse;
import com.distributedjobscheduler.api.dto.RunResponse;
import com.distributedjobscheduler.api.mapper.RunApiMapper;
import com.distributedjobscheduler.application.result.RunReplayResult;
import com.distributedjobscheduler.application.result.RunWithJob;
import com.distributedjobscheduler.application.service.DlqReplayService;
import com.distributedjobscheduler.application.service.RunQueryService;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Run inspection and single-run replay endpoints.
 *
 * <p>Ownership and replay eligibility live in the application services; this
 * adapter only binds route parameters and delegates.
 */
@RestController
@RequestMapping("/runs")
public class RunController {

    private final RunQueryService queryService;
    private final DlqReplayService replayService;
    private final RunApiMapper mapper;
    private final ActorResolver actorResolver;

    public RunController(
            RunQueryService queryService,
            DlqReplayService replayService,
            RunApiMapper mapper,
            ActorResolver actorResolver) {
        this.queryService = queryService;
        this.replayService = replayService;
        this.mapper = mapper;
        this.actorResolver = actorResolver;
    }

    @GetMapping("/{runId}")
    public RunResponse get(
            @PathVariable UUID runId,
            Authentication authentication) {

        RunWithJob run = queryService.getRun(
                runId, actorResolver.resolve(authentication));
        return mapper.toResponse(run);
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
