package com.distributedjobscheduler.application.support;

import com.distributedjobscheduler.application.exception.InvalidCursorException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

/**
 * Opaque, URL-safe encoding of a {@link RunCursor}.
 *
 * <p>The wire value is treated as opaque so the internal ordering key can change
 * without breaking clients; malformed values surface as a 400, never a 500.
 */
public final class RunCursorCodec {

    private RunCursorCodec() {
    }

    public static String encode(RunCursor cursor) {
        String raw = cursor.createdAt() + "|" + cursor.id();
        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    public static RunCursor decode(String encoded) {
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
            return new RunCursor(Instant.parse(parts[0]), UUID.fromString(parts[1]));
        } catch (InvalidCursorException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new InvalidCursorException("Invalid cursor");
        }
    }
}
