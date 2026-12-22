package com.coffeeshop.order;

import java.util.List;

public record CreateOrderRequest(String customerName, List<OrderItemRequest> items) {
}
