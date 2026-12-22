package com.coffeeshop.pricing;

import com.coffeeshop.catalog.CatalogItem;
import com.coffeeshop.catalog.CatalogOffer;
import com.coffeeshop.catalog.CatalogSnapshot;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/**
 * Pure pricing policy. No database access: callers supply the catalogue snapshot
 * read inside their transaction. All arithmetic is integral minor units.
 */
@Service
public class PricingService {

    public PriceBreakdown price(List<PriceRequestLine> requested, CatalogSnapshot catalog) {
        if (requested == null || requested.isEmpty()) {
            throw new IllegalArgumentException("At least one line is required");
        }
        Map<String, CatalogItem> byId = catalog.items().stream()
                .collect(Collectors.toMap(CatalogItem::id, Function.identity()));
        List<PricedLine> lines = new ArrayList<>();
        Map<String, Integer> remaining = new LinkedHashMap<>();
        long subtotal = 0;
        for (PriceRequestLine request : requested) {
            CatalogItem item = byId.get(request.itemId());
            if (item == null || !item.active()) {
                throw new IllegalArgumentException("Unknown or inactive item: " + request.itemId());
            }
            if (request.quantity() < 1 || remaining.containsKey(item.id())) {
                throw new IllegalArgumentException("Invalid or duplicate priced line: " + request.itemId());
            }
            if (!catalog.currency().equals(item.currency())) {
                throw new IllegalArgumentException("Catalogue currency mismatch for item: " + item.id());
            }
            long lineTotal = Math.multiplyExact(item.priceMinor(), (long) request.quantity());
            subtotal = Math.addExact(subtotal, lineTotal);
            remaining.put(item.id(), request.quantity());
            lines.add(new PricedLine(item.id(), item.name(), item.priceMinor(), request.quantity(), lineTotal));
        }

        // Highest saving per bundle first; id is the deterministic tie-breaker.
        // Remaining quantities are consumed, so an item unit can belong to at most one bundle.
        List<CatalogOffer> offers = catalog.activeOffers().stream()
                .sorted(Comparator.comparingLong((CatalogOffer offer) -> savings(offer, byId)).reversed()
                        .thenComparing(CatalogOffer::id))
                .toList();
        long totalDiscount = 0;
        List<DiscountAllocation> discounts = new ArrayList<>();
        for (CatalogOffer offer : offers) {
            if (offer.firstItemId().equals(offer.secondItemId())) {
                continue; // A pair must consist of two distinct item ids.
            }
            Integer remainingFirst = remaining.get(offer.firstItemId());
            Integer remainingSecond = remaining.get(offer.secondItemId());
            CatalogItem first = byId.get(offer.firstItemId());
            CatalogItem second = byId.get(offer.secondItemId());
            if (remainingFirst == null || remainingSecond == null || first == null || second == null
                    || !first.active() || !second.active()) {
                continue;
            }
            int bundles = Math.min(remainingFirst, remainingSecond);
            long unitDiscount = savings(offer, byId);
            if (bundles <= 0 || unitDiscount <= 0) {
                continue;
            }
            long discount = Math.multiplyExact(unitDiscount, (long) bundles);
            totalDiscount = Math.addExact(totalDiscount, discount);
            remaining.put(first.id(), remainingFirst - bundles);
            remaining.put(second.id(), remainingSecond - bundles);
            discounts.add(new DiscountAllocation(offer.id(), offer.name(), bundles, unitDiscount, discount));
        }
        long total = Math.subtractExact(subtotal, totalDiscount);
        return new PriceBreakdown(List.copyOf(lines), List.copyOf(discounts), subtotal, totalDiscount, total);
    }

    private static long savings(CatalogOffer offer, Map<String, CatalogItem> byId) {
        CatalogItem first = byId.get(offer.firstItemId());
        CatalogItem second = byId.get(offer.secondItemId());
        if (first == null || second == null) {
            return 0;
        }
        return Math.subtractExact(Math.addExact(first.priceMinor(), second.priceMinor()), offer.bundlePriceMinor());
    }
}
