package com.coffeeshop.catalog;

public record ComboOfferView(
        String id,
        String name,
        String firstItemId,
        String secondItemId,
        long bundlePriceMinor,
        boolean active) {
}
