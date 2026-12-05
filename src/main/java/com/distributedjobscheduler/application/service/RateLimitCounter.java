package com.distributedjobscheduler.application.service;

import com.distributedjobscheduler.infrastructure.persistence.RateLimitBucketRepository;
import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Commits one rate-limit increment in its own transaction.
 *
 * <p>{@code REQUIRES_NEW} matters: the rejected request's business transaction rolls
 * back, but the count that caused the rejection (and every earlier attempt) must
 * survive so a retrying caller cannot reset its own budget.
 */
@Service
public class RateLimitCounter {

    private final RateLimitBucketRepository repository;

    public RateLimitCounter(RateLimitBucketRepository repository) {
        this.repository = repository;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RateLimitBucketRepository.BucketSnapshot consume(
            String bucketKey,
            Instant windowStart,
            Instant now) {

        return repository.consume(bucketKey, windowStart, now);
    }
}
