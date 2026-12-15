package co.com.cordillera.application.port;

import java.time.Instant;

public interface PageCursors {
    record Cursor(String scope, Instant from, Instant until, Instant beforeTime,
                  long beforeId, int size, Instant expiresAt) { }

    String scope(String document, String account);
    String encode(Cursor cursor);
    Cursor decode(String token);
}
