package com.coffeeshop.pricing;

public record PricedLine(
        String itemId,
        String name,
        long unitPriceMinor,
        int quantity,
        long lineTotalMinor) {
}
