package com.coffeeshop.receipt;

import com.coffeeshop.common.ApiException;
import com.coffeeshop.common.OrderIds;
import com.coffeeshop.order.OrderRepository;
import com.coffeeshop.order.OrderRow;
import com.coffeeshop.order.OrderStatus;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReceiptService {

    private final OrderRepository orderRepository;

    public ReceiptService(OrderRepository orderRepository) {
        this.orderRepository = orderRepository;
    }

    @Transactional(readOnly = true)
    public ReceiptView receipt(String rawOrderId) {
        String orderId = OrderIds.normalize(rawOrderId);
        OrderRow order = orderRepository.findRow(orderId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order was not found."));
        if (order.status() != OrderStatus.PAID) {
            throw new ApiException(HttpStatus.CONFLICT, "ORDER_NOT_PAID",
                    "Receipt is available only after confirmed payment.");
        }
        return orderRepository.findReceipt(orderId)
                .orElseThrow(() -> new IllegalStateException("PAID order has no receipt: " + orderId));
    }
}
