package com.coffeeshop.pricing;

import static org.assertj.core.api.Assertions.assertThat;

import com.coffeeshop.catalog.CatalogItem;
import com.coffeeshop.catalog.CatalogOffer;
import com.coffeeshop.catalog.CatalogSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

class PricingServiceTest {

    private final PricingService pricing = new PricingService();
    private final CatalogItem cappuccino = item("cappuccino", "Cappuccino", 450, 10);
    private final CatalogItem croissant = item("croissant", "Croissant", 350, 8);
    private final CatalogItem cookie = item("cookie", "Cookie", 250, 12);
    private final CatalogOffer seededOffer = new CatalogOffer(
            "coffee-pastry", "Coffee and pastry", cappuccino.id(), croissant.id(), 700, true);

    @Test
    void appliesTheSeededComboToTheReferenceOrder() {
        PriceBreakdown result = pricing.price(
                List.of(line("cappuccino", 2), line("croissant", 1)),
                snapshot(List.of(seededOffer)));

        assertThat(result.subtotalMinor()).isEqualTo(1250);
        assertThat(result.discountMinor()).isEqualTo(100);
        assertThat(result.totalMinor()).isEqualTo(1150);
        assertThat(result.lines()).containsExactly(
                new PricedLine("cappuccino", "Cappuccino", 450, 2, 900),
                new PricedLine("croissant", "Croissant", 350, 1, 350));
        assertThat(result.discounts()).containsExactly(
                new DiscountAllocation("coffee-pastry", "Coffee and pastry", 1, 100, 100));
    }

    @Test
    void appliesOneBundlePerCompletePairAndNeverUsesAUnitTwice() {
        PriceBreakdown result = pricing.price(
                List.of(line("cappuccino", 3), line("croissant", 2)),
                snapshot(List.of(seededOffer)));

        assertThat(result.subtotalMinor()).isEqualTo(2050);
        assertThat(result.discountMinor()).isEqualTo(200);
        assertThat(result.totalMinor()).isEqualTo(1850);
        assertThat(result.discounts()).hasSize(1);
        assertThat(result.discounts().get(0).bundleCount()).isEqualTo(2);
        assertThat(result.discounts().get(0).discountMinor()).isEqualTo(200);
    }

    @Test
    void chargesRegularPricesWhenOnlyOneSideOrTooFewUnitsArePresent() {
        for (List<PriceRequestLine> lines : List.of(
                List.of(line("cappuccino", 2)),
                List.of(line("croissant", 2)),
                List.of(line("cappuccino", 1), line("cookie", 1)))) {
            PriceBreakdown result = pricing.price(lines, snapshot(List.of(seededOffer)));
            assertThat(result.discountMinor()).isZero();
            assertThat(result.discounts()).isEmpty();
            assertThat(result.totalMinor()).isEqualTo(result.subtotalMinor());
        }
    }

    @Test
    void treatsOneOfEachAsAFullBundleAndIsExactAtLargeQuantities() {
        PriceBreakdown single = pricing.price(
                List.of(line("croissant", 1), line("cappuccino", 1)), snapshot(List.of(seededOffer)));
        assertThat(single.lines()).extracting(PricedLine::itemId).containsExactly("croissant", "cappuccino");
        assertThat(single.subtotalMinor()).isEqualTo(800);
        assertThat(single.discountMinor()).isEqualTo(100);
        assertThat(single.totalMinor()).isEqualTo(700);

        PriceBreakdown large = pricing.price(
                List.of(line("cappuccino", 20), line("croissant", 20)), snapshot(List.of(seededOffer)));
        assertThat(large.subtotalMinor()).isEqualTo(16_000);
        assertThat(large.discountMinor()).isEqualTo(2_000);
        assertThat(large.totalMinor()).isEqualTo(14_000);
    }

    @Test
    void ignoresNonPositiveOffersAndAllocatesOverlappingOffersGreedilyBySavings() {
        CatalogOffer notSaving = offer("no-saving", cappuccino.id(), cookie.id(), 800, true);
        CatalogOffer best = offer("big-bundle", cappuccino.id(), croissant.id(), 500, true);
        CatalogOffer second = offer("small-bundle", cappuccino.id(), cookie.id(), 600, true);

        PriceBreakdown result = pricing.price(
                List.of(line("cappuccino", 2), line("croissant", 1), line("cookie", 1)),
                snapshot(List.of(notSaving, second, best)));

        // cappuccino has two units: one goes to the larger saving (300), the other to the cookie bundle (100).
        assertThat(result.discounts()).extracting(DiscountAllocation::offerId)
                .containsExactly("big-bundle", "small-bundle");
        assertThat(result.subtotalMinor()).isEqualTo(1500);
        assertThat(result.discountMinor()).isEqualTo(400);
        assertThat(result.totalMinor()).isEqualTo(1100);
    }

    @Test
    void ignoresInactiveOffers() {
        PriceBreakdown result = pricing.price(
                List.of(line("cappuccino", 2), line("croissant", 1)),
                snapshot(List.of(offer("coffee-pastry", cappuccino.id(), croissant.id(), 700, false))));

        assertThat(result.discountMinor()).isZero();
        assertThat(result.totalMinor()).isEqualTo(1250);
    }

    private static CatalogItem item(String id, String name, long price, int stock) {
        return new CatalogItem(id, "category", name, price, "USD", stock, true);
    }

    private static CatalogOffer offer(String id, String first, String second, long bundlePrice, boolean active) {
        return new CatalogOffer(id, "Offer " + id, first, second, bundlePrice, active);
    }

    private CatalogSnapshot snapshot(List<CatalogOffer> offers) {
        return new CatalogSnapshot("USD", List.of(), List.of(cappuccino, croissant, cookie),
                offers.stream().filter(CatalogOffer::active).toList());
    }

    private static PriceRequestLine line(String itemId, int quantity) {
        return new PriceRequestLine(itemId, quantity);
    }
}
