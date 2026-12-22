package com.coffeeshop.catalog;

public record MenuItemView(
        String id,
        String categoryId,
        String name,
        long priceMinor,
        String currency,
        int availableStock,
        boolean available) {
}
