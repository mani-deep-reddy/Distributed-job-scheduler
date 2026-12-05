package com.distributedjobscheduler.infrastructure.persistence;

import com.distributedjobscheduler.domain.model.JobRun;
import com.distributedjobscheduler.domain.policy.JobRunStatus;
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
 * Maps a {@code job_runs} row, normalizing timestamp and nullable JSONB columns.
 */
@Component
class JobRunRowMapper implements RowMapper<JobRun> {

    private final ObjectMapper objectMapper;

    JobRunRowMapper(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public JobRun mapRow(ResultSet rs, int rowNum) throws SQLException {
        Long durationMs = rs.getObject("duration_ms", Long.class);
        return new JobRun(
                rs.getObject("id", UUID.class),
                rs.getObject("job_id", UUID.class),
                SqlTime.toInstant(rs.getObject("scheduled_for", OffsetDateTime.class)),
                SqlTime.toInstant(rs.getObject("next_run_at", OffsetDateTime.class)),
                JobRunStatus.valueOf(rs.getString("status")),
                rs.getInt("attempt"),
                rs.getString("claimed_by_instance"),
                SqlTime.toInstant(rs.getObject("lease_expires_at", OffsetDateTime.class)),
                SqlTime.toInstant(rs.getObject("started_at", OffsetDateTime.class)),
                SqlTime.toInstant(rs.getObject("finished_at", OffsetDateTime.class)),
                durationMs,
                readNullableJson(rs.getString("result_summary")),
                rs.getString("failure_code"),
                rs.getString("failure_reason"),
                rs.getBoolean("retryable"),
                SqlTime.toInstant(rs.getObject("created_at", OffsetDateTime.class)),
                SqlTime.toInstant(rs.getObject("updated_at", OffsetDateTime.class)));
    }

    private JsonNode readNullableJson(String value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.readTree(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not read run result_summary JSON", e);
        }
    }
}
