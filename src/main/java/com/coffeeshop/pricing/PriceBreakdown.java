package com.coffeeshop.pricing;

import java.util.List;

public record PriceBreakdown(
        List<PricedLine> lines,
        List<DiscountAllocation> discounts,
        long subtotalMinor,
        long discountMinor,
        long totalMinor) {
}
