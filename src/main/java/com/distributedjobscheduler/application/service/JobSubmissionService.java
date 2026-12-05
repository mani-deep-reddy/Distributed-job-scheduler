package com.distributedjobscheduler.application.service;

import com.distributedjobscheduler.application.command.CreateJobCommand;
import com.distributedjobscheduler.application.result.JobCreationResult;
import com.distributedjobscheduler.application.support.Actor;
import org.springframework.stereotype.Service;

/**
 * Ingestion boundary: rate limiting runs before the transactional job insert.
 *
 * <p>The rate-limit counter commits in its own transaction ({@code REQUIRES_NEW}),
 * so it must not be nested inside {@link JobIngestionService#create}'s transaction.
 * Keeping the two steps separate also means a rejected request never opens the
 * longer ingestion transaction.
 */
@Service
public class JobSubmissionService {

    private final ApiRateLimiter rateLimiter;
    private final JobIngestionService ingestionService;

    public JobSubmissionService(
            ApiRateLimiter rateLimiter,
            JobIngestionService ingestionService) {
        this.rateLimiter = rateLimiter;
        this.ingestionService = ingestionService;
    }

    public JobCreationResult create(
            CreateJobCommand command,
            Actor actor,
            String idempotencyKey) {

        rateLimiter.checkIngestion(actor.ownerId());
        return ingestionService.create(command, actor, idempotencyKey);
    }
}
