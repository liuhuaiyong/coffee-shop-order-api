package com.coffeeshop.order;

import java.time.Instant;
import java.util.List;

public record OrderView(
        String id,
        String orderNumber,
        String customerName,
        OrderStatus status,
        String currency,
        List<OrderLineView> lines,
        long subtotalMinor,
        long discountMinor,
        long totalMinor,
        Instant createdAt,
        Instant paidAt) {
}
