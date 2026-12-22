package com.coffeeshop.owner;

import com.coffeeshop.order.OrderView;
import java.util.List;

public record PaidOrdersResponse(List<OrderView> orders) {
}
