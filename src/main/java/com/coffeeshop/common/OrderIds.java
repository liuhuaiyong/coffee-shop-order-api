package com.coffeeshop.common;

import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;

public final class OrderIds {

    private static final Pattern UUID = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    private OrderIds() {
    }

    public static String normalize(String raw) {
        if (raw == null || !UUID.matcher(raw).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ORDER_ID", "orderId must be a UUID.");
        }
        return raw.toLowerCase(Locale.ROOT);
    }
}
