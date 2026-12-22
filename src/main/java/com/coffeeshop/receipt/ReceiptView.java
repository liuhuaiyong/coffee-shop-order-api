package com.coffeeshop.receipt;

import com.coffeeshop.order.OrderLineView;
import java.time.Instant;
import java.util.List;

public record ReceiptView(
        String orderNumber,
        String customerName,
        String currency,
        List<OrderLineView> lines,
        long subtotalMinor,
        long discountMinor,
        long totalMinor,
        Instant paidAt) {
}
