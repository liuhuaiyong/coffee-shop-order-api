package com.coffeeshop.pricing;

public record DiscountAllocation(
        String offerId,
        String offerName,
        int bundleCount,
        long unitDiscountMinor,
        long discountMinor) {
}
