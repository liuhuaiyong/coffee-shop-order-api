package com.coffeeshop.order;

import java.time.Instant;

/** Persistence projection; lines are stored separately and loaded only when needed. */
public record OrderRow(
        String id,
        String orderNumber,
        String customerName,
        OrderStatus status,
        String currency,
        long subtotalMinor,
        long discountMinor,
        long totalMinor,
        Instant createdAt,
        Instant paidAt) {
}
