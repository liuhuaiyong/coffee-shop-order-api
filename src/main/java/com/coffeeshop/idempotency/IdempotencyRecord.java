package com.coffeeshop.idempotency;

public record IdempotencyRecord(String requestHash, Integer responseStatus, String responseBody) {
}
