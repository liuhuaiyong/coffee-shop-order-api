package com.coffeeshop.catalog;

public record CatalogOffer(
        String id,
        String name,
        String firstItemId,
        String secondItemId,
        long bundlePriceMinor,
        boolean active) {
}
