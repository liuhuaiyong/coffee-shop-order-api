package com.coffeeshop.order;

public record OrderLineView(
        String itemId,
        String name,
        long unitPriceMinor,
        int quantity,
        long lineTotalMinor) {
}
