package com.coffeeshop.catalog;

public record CatalogItem(
        String id,
        String categoryId,
        String name,
        long priceMinor,
        String currency,
        int availableStock,
        boolean active) {
}
