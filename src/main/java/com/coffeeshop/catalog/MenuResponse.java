package com.coffeeshop.catalog;

import java.util.List;

public record MenuResponse(
        String currency,
        List<CategoryView> categories,
        List<MenuItemView> items,
        List<ComboOfferView> comboOffers) {
}
