package com.coffeeshop.payment;

import com.coffeeshop.order.OrderView;

public record PaymentResultView(PaymentOutcome outcome, OrderView order) {
}
