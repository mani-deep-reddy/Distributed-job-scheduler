package com.distributedjobscheduler.application.support;

import com.distributedjobscheduler.application.exception.InvalidCursorException;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RunCursorCodecTest {

    @Test
    void roundTripsAnOpaquePosition() {
        RunCursor cursor = new RunCursor(
                Instant.parse("2026-01-01T00:00:00.123456Z"),
                UUID.randomUUID());

        RunCursor decoded = RunCursorCodec.decode(RunCursorCodec.encode(cursor));

        assertThat(decoded).isEqualTo(cursor);
    }

    @Test
    void rejectsBlankAndMalformedValues() {
        assertThatThrownBy(() -> RunCursorCodec.decode(null))
                .isInstanceOf(InvalidCursorException.class);
        assertThatThrownBy(() -> RunCursorCodec.decode("  "))
                .isInstanceOf(InvalidCursorException.class);
        assertThatThrownBy(() -> RunCursorCodec.decode("%%%"))
                .isInstanceOf(InvalidCursorException.class);
        assertThatThrownBy(() -> RunCursorCodec.decode("bm90LWEtY3Vyc29y"))
                .isInstanceOf(InvalidCursorException.class);
    }
}
