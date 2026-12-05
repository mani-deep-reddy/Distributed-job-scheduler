package com.distributedjobscheduler.api.controller;

import com.distributedjobscheduler.api.dto.CancelJobResponse;
import com.distributedjobscheduler.api.dto.CreateJobRequest;
import com.distributedjobscheduler.api.dto.JobPageResponse;
import com.distributedjobscheduler.api.dto.JobResponse;
import com.distributedjobscheduler.api.dto.RunPageResponse;
import com.distributedjobscheduler.api.dto.TriggerJobResponse;
import com.distributedjobscheduler.api.mapper.JobApiMapper;
import com.distributedjobscheduler.api.mapper.RunApiMapper;
import com.distributedjobscheduler.application.command.CreateJobCommand;
import com.distributedjobscheduler.application.result.CancelJobResult;
import com.distributedjobscheduler.application.result.JobCreationResult;
import com.distributedjobscheduler.application.result.JobPageResult;
import com.distributedjobscheduler.application.result.JobWithDependencies;
import com.distributedjobscheduler.application.result.RunPageResult;
import com.distributedjobscheduler.application.result.TriggerJobResult;
import com.distributedjobscheduler.application.service.JobControlService;
import com.distributedjobscheduler.application.service.JobQueryService;
import com.distributedjobscheduler.application.service.JobSubmissionService;
import com.distributedjobscheduler.application.service.RunQueryService;
import com.distributedjobscheduler.application.support.JobCursor;
import com.distributedjobscheduler.application.support.JobCursorCodec;
import com.distributedjobscheduler.application.support.RunCursor;
import com.distributedjobscheduler.application.support.RunCursorCodec;
import com.distributedjobscheduler.domain.policy.JobRunStatus;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Thin HTTP adapter for job ingestion, inspection, and control.
 *
 * <p>Routing, validation annotations, and status selection live here; all business
 * rules (rate limiting, idempotency, state transitions, cascade semantics) stay in
 * services. Owner identity is resolved once per request through
 * {@link ActorResolver}.
 */
@RestController
@RequestMapping("/jobs")
public class JobController {

    private final JobSubmissionService submissionService;
    private final JobQueryService queryService;
    private final RunQueryService runQueryService;
    private final JobControlService controlService;
    private final JobApiMapper mapper;
    private final RunApiMapper runMapper;
    private final ActorResolver actorResolver;

    public JobController(
            JobSubmissionService submissionService,
            JobQueryService queryService,
            RunQueryService runQueryService,
            JobControlService controlService,
            JobApiMapper mapper,
            RunApiMapper runMapper,
            ActorResolver actorResolver) {
        this.submissionService = submissionService;
        this.queryService = queryService;
        this.runQueryService = runQueryService;
        this.controlService = controlService;
        this.mapper = mapper;
        this.runMapper = runMapper;
        this.actorResolver = actorResolver;
    }

    @PostMapping
    public ResponseEntity<JobResponse> create(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody CreateJobRequest request,
            Authentication authentication) {

        CreateJobCommand command = mapper.toCommand(request);
        JobCreationResult result = submissionService.create(
                command, actorResolver.resolve(authentication), idempotencyKey);

        // ONE_OFF without dependencies is complete on insert (201). CRON and DAG
        // jobs still need asynchronous scheduler work, so they return 202.
        HttpStatus status = result.acceptedAsynchronously()
                ? HttpStatus.ACCEPTED
                : HttpStatus.CREATED;

        return ResponseEntity.status(status)
                .location(URI.create("/jobs/" + result.job().id()))
                .body(mapper.toResponse(result));
    }

    @GetMapping
    public JobPageResponse list(
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "" + PageLimits.DEFAULT) int limit,
            Authentication authentication) {

        PageLimits.requireValid(limit);
        JobCursor decodedCursor = cursor == null || cursor.isBlank()
                ? null
                : JobCursorCodec.decode(cursor);
        JobPageResult result = queryService.listJobs(
                actorResolver.resolve(authentication), decodedCursor, limit);
        return mapper.toResponse(result);
    }

    @GetMapping("/{id}")
    public JobResponse get(@PathVariable UUID id, Authentication authentication) {
        JobWithDependencies result = queryService.getJob(
                id, actorResolver.resolve(authentication));
        return mapper.toResponse(result);
    }

    @GetMapping("/{id}/runs")
    public RunPageResponse listRuns(
            @PathVariable UUID id,
            @RequestParam(required = false) JobRunStatus status,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "" + PageLimits.DEFAULT) int limit,
            Authentication authentication) {

        PageLimits.requireValid(limit);
        RunCursor decodedCursor = cursor == null || cursor.isBlank()
                ? null
                : RunCursorCodec.decode(cursor);
        RunPageResult result = runQueryService.listJobRuns(
                id,
                status,
                decodedCursor,
                limit,
                actorResolver.resolve(authentication));
        return runMapper.toResponse(result);
    }

    @PostMapping("/{id}/pause")
    public JobResponse pause(@PathVariable UUID id, Authentication authentication) {
        return mapper.toResponse(controlService.pause(
                id, actorResolver.resolve(authentication)));
    }

    @PostMapping("/{id}/resume")
    public JobResponse resume(@PathVariable UUID id, Authentication authentication) {
        return mapper.toResponse(controlService.resume(
                id, actorResolver.resolve(authentication)));
    }

    @PostMapping("/{id}/trigger")
    public ResponseEntity<TriggerJobResponse> trigger(
            @PathVariable UUID id,
            Authentication authentication) {

        TriggerJobResult result = controlService.trigger(
                id, actorResolver.resolve(authentication));
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(mapper.toResponse(result));
    }

    @PostMapping("/{id}/cancel")
    public CancelJobResponse cancel(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "false") boolean cascade,
            Authentication authentication) {

        CancelJobResult result = controlService.cancel(
                id, cascade, actorResolver.resolve(authentication));
        return mapper.toResponse(result);
    }
}
