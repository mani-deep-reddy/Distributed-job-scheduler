package com.distributedjobscheduler.api.controller;

import com.distributedjobscheduler.api.dto.CancelJobResponse;
import com.distributedjobscheduler.api.dto.CreateJobRequest;
import com.distributedjobscheduler.api.dto.JobPageResponse;
import com.distributedjobscheduler.api.dto.JobResponse;
import com.distributedjobscheduler.api.dto.TriggerJobResponse;
import com.distributedjobscheduler.api.mapper.JobApiMapper;
import com.distributedjobscheduler.application.command.CreateJobCommand;
import com.distributedjobscheduler.application.exception.InvalidJobRequestException;
import com.distributedjobscheduler.application.result.CancelJobResult;
import com.distributedjobscheduler.application.result.JobCreationResult;
import com.distributedjobscheduler.application.result.JobPageResult;
import com.distributedjobscheduler.application.result.JobWithDependencies;
import com.distributedjobscheduler.application.result.TriggerJobResult;
import com.distributedjobscheduler.application.service.JobControlService;
import com.distributedjobscheduler.application.service.JobIngestionService;
import com.distributedjobscheduler.application.service.JobQueryService;
import com.distributedjobscheduler.application.support.Actor;
import com.distributedjobscheduler.application.support.JobCursor;
import com.distributedjobscheduler.application.support.JobCursorCodec;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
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
 * rules (idempotency, state transitions, cascade semantics) stay in services.
 */
@RestController
@RequestMapping("/jobs")
public class JobController {

    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 100;

    private final JobIngestionService ingestionService;
    private final JobQueryService queryService;
    private final JobControlService controlService;
    private final JobApiMapper mapper;

    public JobController(
            JobIngestionService ingestionService,
            JobQueryService queryService,
            JobControlService controlService,
            JobApiMapper mapper) {
        this.ingestionService = ingestionService;
        this.queryService = queryService;
        this.controlService = controlService;
        this.mapper = mapper;
    }

    @PostMapping
    public ResponseEntity<JobResponse> create(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody CreateJobRequest request,
            Authentication authentication) {

        CreateJobCommand command = mapper.toCommand(request);
        JobCreationResult result = ingestionService.create(
                command, actor(authentication), idempotencyKey);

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
            @RequestParam(defaultValue = "" + DEFAULT_LIMIT) int limit,
            Authentication authentication) {

        // Guard page size here so the repository never receives an unbounded scan.
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new InvalidJobRequestException(
                    "INVALID_LIMIT", "limit must be between 1 and " + MAX_LIMIT);
        }

        JobCursor decodedCursor = cursor == null || cursor.isBlank()
                ? null
                : JobCursorCodec.decode(cursor);
        JobPageResult result = queryService.listJobs(
                actor(authentication), decodedCursor, limit);
        return mapper.toResponse(result);
    }

    @GetMapping("/{id}")
    public JobResponse get(@PathVariable UUID id, Authentication authentication) {
        JobWithDependencies result = queryService.getJob(id, actor(authentication));
        return mapper.toResponse(result);
    }

    @PostMapping("/{id}/pause")
    public JobResponse pause(@PathVariable UUID id, Authentication authentication) {
        return mapper.toResponse(controlService.pause(id, actor(authentication)));
    }

    @PostMapping("/{id}/resume")
    public JobResponse resume(@PathVariable UUID id, Authentication authentication) {
        return mapper.toResponse(controlService.resume(id, actor(authentication)));
    }

    @PostMapping("/{id}/trigger")
    public ResponseEntity<TriggerJobResponse> trigger(
            @PathVariable UUID id,
            Authentication authentication) {

        TriggerJobResult result = controlService.trigger(id, actor(authentication));
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(mapper.toResponse(result));
    }

    @PostMapping("/{id}/cancel")
    public CancelJobResponse cancel(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "false") boolean cascade,
            Authentication authentication) {

        CancelJobResult result = controlService.cancel(
                id, cascade, actor(authentication));
        return mapper.toResponse(result);
    }

    private Actor actor(Authentication authentication) {
        // SecurityConfig already rejects unauthenticated calls; this check is
        // defense in depth so a misconfigured filter chain cannot bypass auditing.
        if (authentication == null
                || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken) {
            throw new AuthenticationCredentialsNotFoundException(
                    "Authentication is required");
        }

        boolean admin = authentication.getAuthorities().stream()
                .anyMatch(authority -> "ROLE_ADMIN".equals(authority.getAuthority()));
        return new Actor(authentication.getName(), admin);
    }
}
