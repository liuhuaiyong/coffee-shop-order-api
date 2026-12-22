package com.coffeeshop.common;

import org.springframework.http.HttpStatus;

public final class IdempotencyKeys {

    private IdempotencyKeys() {
    }

    public static String requireValid(String raw) {
        if (raw == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_REQUIRED", "Idempotency-Key header is required.");
        }
        if (raw.length() < 8 || raw.length() > 128 || raw.trim().isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_IDEMPOTENCY_KEY",
                    "Idempotency-Key must contain between 8 and 128 non-blank characters.");
        }
        return raw;
    }
}
