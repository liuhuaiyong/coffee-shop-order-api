package com.coffeeshop.owner;

import com.coffeeshop.common.ApiException;
import com.coffeeshop.order.OrderRepository;
import com.coffeeshop.order.OrderView;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OwnerOrderService {

    private final OrderRepository orderRepository;

    public OwnerOrderService(OrderRepository orderRepository) {
        this.orderRepository = orderRepository;
    }

    @Transactional(readOnly = true)
    public PaidOrdersResponse paidOrders(String status) {
        if (status != null && !"PAID".equals(status)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_STATUS_FILTER", "status must be PAID.");
        }
        List<OrderView> orders = orderRepository.findPaidOrders();
        return new PaidOrdersResponse(orders);
    }
}
