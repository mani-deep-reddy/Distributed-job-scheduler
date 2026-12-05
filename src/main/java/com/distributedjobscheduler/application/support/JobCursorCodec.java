package com.distributedjobscheduler.application.support;

import com.distributedjobscheduler.application.exception.InvalidCursorException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

/**
 * Opaque, URL-safe cursor encoding a {@code (created_at, id)} keyset position.
 *
 * <p>Clients must treat the value as opaque so the internal pagination key can
 * change without a breaking API change.
 */
public final class JobCursorCodec {

    private JobCursorCodec() {
    }

    public static String encode(JobCursor cursor) {
        String raw = cursor.createdAt() + "|" + cursor.id();
        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    public static JobCursor decode(String encoded) {
        if (encoded == null || encoded.isBlank()) {
            throw new InvalidCursorException("Cursor must not be blank");
        }
        try {
            String raw = new String(
                    Base64.getUrlDecoder().decode(encoded),
                    StandardCharsets.UTF_8);
            String[] parts = raw.split("\\|", -1);
            if (parts.length != 2) {
                throw new InvalidCursorException("Invalid cursor format");
            }
            return new JobCursor(Instant.parse(parts[0]), UUID.fromString(parts[1]));
        } catch (InvalidCursorException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new InvalidCursorException("Invalid cursor");
        }
    }
}
