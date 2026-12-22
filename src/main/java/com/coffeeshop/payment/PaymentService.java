package com.coffeeshop.payment;

import com.coffeeshop.catalog.CatalogRepository;
import com.coffeeshop.common.ApiException;
import com.coffeeshop.common.IdempotencyKeys;
import com.coffeeshop.common.OrderIds;
import com.coffeeshop.common.RequestHasher;
import com.coffeeshop.common.Timestamps;
import com.coffeeshop.idempotency.IdempotencyRecord;
import com.coffeeshop.idempotency.IdempotencyStore;
import com.coffeeshop.order.OrderLineView;
import com.coffeeshop.order.OrderRepository;
import com.coffeeshop.order.OrderRow;
import com.coffeeshop.order.OrderService;
import com.coffeeshop.order.OrderStatus;
import com.coffeeshop.order.OrderView;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    private final OrderRepository orderRepository;
    private final CatalogRepository catalogRepository;
    private final IdempotencyStore idempotencyStore;
    private final RequestHasher requestHasher;
    private final ObjectMapper objectMapper;
    private final Timestamps timestamps;
    private final TransactionTemplate transactionTemplate;

    public PaymentService(OrderRepository orderRepository, CatalogRepository catalogRepository,
                          IdempotencyStore idempotencyStore, RequestHasher requestHasher,
                          ObjectMapper objectMapper, Timestamps timestamps,
                          PlatformTransactionManager transactionManager) {
        this.orderRepository = orderRepository;
        this.catalogRepository = catalogRepository;
        this.idempotencyStore = idempotencyStore;
        this.requestHasher = requestHasher;
        this.objectMapper = objectMapper;
        this.timestamps = timestamps;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public PaymentResultView pay(String rawOrderId, String rawIdempotencyKey, MockPaymentRequest request) {
        String orderId = OrderIds.normalize(rawOrderId);
        String key = IdempotencyKeys.requireValid(rawIdempotencyKey);
        RequestedOutcome requestedOutcome = validate(request);
        String scope = IdempotencyStore.paymentScope(orderId);
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("outcome", requestedOutcome.name());
        String requestHash = requestHasher.sha256(canonical);

        return transactionTemplate.execute(status -> {
            // Serializes every payment attempt for this order. The lock is held until commit,
            // so two different keys cannot both observe PENDING or both decrement stock.
            OrderRow row = orderRepository.lockById(orderId)
                    .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order was not found."));
            Instant now = timestamps.now();

            IdempotencyRecord existing = idempotencyStore.find(scope, key).orElse(null);
            if (existing != null) {
                if (!existing.requestHash().equals(requestHash)) {
                    throw OrderService.idempotencyReuse();
                }
                if (existing.responseStatus() == null || existing.responseBody() == null) {
                    throw new IllegalStateException("Payment idempotency record is incomplete");
                }
                log.info("payment_idempotent_replay orderId={}", orderId);
                return read(existing.responseBody());
            }

            if (row.status() == OrderStatus.PAID) {
                if (requestedOutcome == RequestedOutcome.DECLINE) {
                    throw new ApiException(HttpStatus.CONFLICT, "ORDER_ALREADY_PAID",
                            "Order has already been paid and cannot be declined.");
                }
                // A fresh key for an approval of an already-paid order is a harmless retry:
                // no stock movement, no new paidAt and no second receipt.
                PaymentResultView alreadyApproved = new PaymentResultView(PaymentOutcome.APPROVED, view(row, orderRepository.loadLines(orderId)));
                record(scope, key, requestHash, alreadyApproved, now);
                log.info("payment_already_paid orderId={} outcome=APPROVED", orderId);
                return alreadyApproved;
            }

            if (requestedOutcome == RequestedOutcome.DECLINE) {
                PaymentResultView declined = new PaymentResultView(PaymentOutcome.DECLINED, view(row, orderRepository.loadLines(orderId)));
                record(scope, key, requestHash, declined, now);
                log.info("payment_declined orderId={} status=PENDING_PAYMENT", orderId);
                return declined;
            }

            // Conditional decrements in a global item order avoid deadlocks between two orders
            // that contain the same items in different request order. Any failure rolls back
            // earlier decrements, the status change and the idempotency record together.
            List<OrderLineView> lines = orderRepository.loadLines(orderId);
            lines.stream().sorted(Comparator.comparing(OrderLineView::itemId)).forEach(line -> {
                int updated = catalogRepository.decrementIfAvailable(line.itemId(), line.quantity());
                if (updated != 1) {
                    Map<String, Object> details = new LinkedHashMap<>();
                    details.put("itemId", line.itemId());
                    details.put("requestedQuantity", line.quantity());
                    details.put("availableStock", catalogRepository.availableStock(line.itemId()));
                    throw new ApiException(HttpStatus.CONFLICT, "INSUFFICIENT_STOCK",
                            "Requested quantity is not available.", details);
                }
            });
            Instant paidAt = now.isBefore(row.createdAt()) ? row.createdAt() : now;
            if (orderRepository.markPaid(orderId, paidAt) != 1) {
                throw new IllegalStateException("PENDING_PAYMENT order could not be marked paid: " + orderId);
            }
            orderRepository.insertReceipt(orderId, paidAt);
            OrderView paidOrder = new OrderView(row.id(), row.orderNumber(), row.customerName(), OrderStatus.PAID,
                    row.currency(), List.copyOf(lines), row.subtotalMinor(), row.discountMinor(), row.totalMinor(),
                    row.createdAt(), paidAt);
            PaymentResultView approved = new PaymentResultView(PaymentOutcome.APPROVED, paidOrder);
            record(scope, key, requestHash, approved, now);
            log.info("payment_approved orderId={} outcome=APPROVED", orderId);
            return approved;
        });
    }

    private void record(String scope, String key, String requestHash, PaymentResultView result, Instant now) {
        idempotencyStore.insertCompleted(scope, key, requestHash, HttpStatus.OK.value(), write(result), now);
    }

    private static RequestedOutcome validate(MockPaymentRequest request) {
        if (request == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST",
                    "Request body is missing or is not valid JSON for this endpoint.");
        }
        if (request.outcome() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PAYMENT_OUTCOME",
                    "outcome must be APPROVE or DECLINE.");
        }
        try {
            return RequestedOutcome.valueOf(request.outcome());
        } catch (IllegalArgumentException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PAYMENT_OUTCOME",
                    "outcome must be APPROVE or DECLINE.");
        }
    }

    private static OrderView view(OrderRow row, List<OrderLineView> lines) {
        return new OrderView(row.id(), row.orderNumber(), row.customerName(), row.status(), row.currency(),
                List.copyOf(lines), row.subtotalMinor(), row.discountMinor(), row.totalMinor(),
                row.createdAt(), row.paidAt());
    }

    private String write(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Could not serialize payment response snapshot", ex);
        }
    }

    private PaymentResultView read(String body) {
        try {
            return objectMapper.readValue(body, PaymentResultView.class);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Stored payment response snapshot is unreadable", ex);
        }
    }
}
