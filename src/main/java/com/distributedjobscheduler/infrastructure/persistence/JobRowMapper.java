package com.distributedjobscheduler.infrastructure.persistence;

import com.distributedjobscheduler.domain.model.Job;
import com.distributedjobscheduler.domain.policy.JobStatus;
import com.distributedjobscheduler.domain.policy.Priority;
import com.distributedjobscheduler.domain.policy.RetryPolicy;
import com.distributedjobscheduler.domain.policy.ScheduleType;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

/**
 * Maps a {@code jobs} row, converting JSONB text back into a Jackson tree.
 */
@Component
class JobRowMapper implements RowMapper<Job> {

    private final ObjectMapper objectMapper;

    JobRowMapper(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public Job mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new Job(
                rs.getObject("id", UUID.class),
                rs.getString("owner_id"),
                rs.getString("idempotency_key"),
                rs.getString("job_type"),
                readJson(rs.getString("payload")),
                ScheduleType.valueOf(rs.getString("schedule_type")),
                SqlTime.toInstant(rs.getObject("scheduled_for", OffsetDateTime.class)),
                rs.getString("cron_expression"),
                Priority.valueOf(rs.getString("priority")),
                new RetryPolicy(
                        rs.getInt("max_retries"),
                        rs.getLong("backoff_base_ms"),
                        rs.getLong("timeout_ms")),
                JobStatus.valueOf(rs.getString("status")),
                rs.getString("failure_code"),
                rs.getString("failure_reason"),
                SqlTime.toInstant(rs.getObject("created_at", OffsetDateTime.class)),
                SqlTime.toInstant(rs.getObject("updated_at", OffsetDateTime.class)));
    }

    private JsonNode readJson(String value) {
        try {
            return objectMapper.readTree(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not read job payload JSON", e);
        }
    }
}
