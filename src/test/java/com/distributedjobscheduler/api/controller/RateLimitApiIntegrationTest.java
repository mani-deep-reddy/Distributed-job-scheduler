package com.distributedjobscheduler.api.controller;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "api.rate-limit.enabled=true",
        "api.rate-limit.requests-per-window=2",
        // A long aligned window keeps the test independent of wall-clock hour
        // boundaries while still exercising the real fixed-window upsert.
        "api.rate-limit.window=365d",
        "api.rate-limit.global-requests-per-window=0"
})
@AutoConfigureMockMvc
class RateLimitApiIntegrationTest extends ApiIntegrationTestSupport {

    @Test
    void rejectsTheRequestThatExceedsTheOwnerWindowWithProblemDetail() throws Exception {
        String body = jsonBody(oneOffPayload(RUN_AT, List.of()));

        mockMvc.perform(jobRequest(body, "rl-1", "rate-owner-a"))
                .andExpect(status().isCreated());
        mockMvc.perform(jobRequest(body, "rl-2", "rate-owner-a"))
                .andExpect(status().isCreated());

        mockMvc.perform(jobRequest(body, "rl-3", "rate-owner-a"))
                .andExpect(status().isTooManyRequests())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"))
                .andExpect(jsonPath("$.scope").value("api"))
                .andExpect(jsonPath("$.retryAfterSeconds").isNumber());

        String retryAfter = mockMvc.perform(
                        jobRequest(body, "rl-4", "rate-owner-a"))
                .andExpect(status().isTooManyRequests())
                .andReturn()
                .getResponse()
                .getHeader(HttpHeaders.RETRY_AFTER);
        assertThat(Long.parseLong(retryAfter)).isPositive();

        // The rejected request must not create a job even though the limiter
        // transaction commits independently of the rolled-back ingestion.
        Integer jobCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM jobs WHERE owner_id = 'rate-owner-a'",
                Integer.class);
        assertThat(jobCount).isEqualTo(2);

        // Every attempt, including rejected ones, stays counted so a retrying
        // caller cannot reset its own budget.
        Integer consumed = jdbc.queryForObject(
                "SELECT request_count FROM rate_limit_buckets WHERE bucket_key = 'owner:rate-owner-a'",
                Integer.class);
        assertThat(consumed).isEqualTo(4);
    }

    @Test
    void oneNoisyOwnerDoesNotConsumeAnotherOwnersBudget() throws Exception {
        String body = jsonBody(oneOffPayload(RUN_AT, List.of()));

        mockMvc.perform(jobRequest(body, "iso-1", "rate-noisy"))
                .andExpect(status().isCreated());
        mockMvc.perform(jobRequest(body, "iso-2", "rate-noisy"))
                .andExpect(status().isCreated());
        mockMvc.perform(jobRequest(body, "iso-3", "rate-noisy"))
                .andExpect(status().isTooManyRequests());

        mockMvc.perform(jobRequest(body, "quiet-1", "rate-quiet"))
                .andExpect(status().isCreated());
    }
}
