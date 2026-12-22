package com.coffeeshop.catalog;

import java.util.List;

public record CatalogSnapshot(
        String currency,
        List<CategoryView> categories,
        List<CatalogItem> items,
        List<CatalogOffer> activeOffers) {
}
