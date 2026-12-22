package com.coffeeshop.order;

import com.coffeeshop.catalog.CatalogItem;
import com.coffeeshop.catalog.CatalogRepository;
import com.coffeeshop.catalog.CatalogSnapshot;
import com.coffeeshop.common.ApiException;
import com.coffeeshop.common.IdempotencyKeys;
import com.coffeeshop.common.OrderIds;
import com.coffeeshop.common.RequestHasher;
import com.coffeeshop.common.Timestamps;
import com.coffeeshop.idempotency.IdempotencyRecord;
import com.coffeeshop.idempotency.IdempotencyStore;
import com.coffeeshop.pricing.PriceBreakdown;
import com.coffeeshop.pricing.PriceRequestLine;
import com.coffeeshop.pricing.PricedLine;
import com.coffeeshop.pricing.PricingService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);
    private static final int MAX_NAME_CODE_POINTS = 80;
    private static final int MAX_QUANTITY = 20;

    private final OrderRepository orderRepository;
    private final CatalogRepository catalogRepository;
    private final PricingService pricingService;
    private final IdempotencyStore idempotencyStore;
    private final RequestHasher requestHasher;
    private final ObjectMapper objectMapper;
    private final Timestamps timestamps;
    private final TransactionTemplate transactionTemplate;

    public OrderService(OrderRepository orderRepository, CatalogRepository catalogRepository,
                        PricingService pricingService, IdempotencyStore idempotencyStore,
                        RequestHasher requestHasher, ObjectMapper objectMapper, Timestamps timestamps,
                        PlatformTransactionManager transactionManager) {
        this.orderRepository = orderRepository;
        this.catalogRepository = catalogRepository;
        this.pricingService = pricingService;
        this.idempotencyStore = idempotencyStore;
        this.requestHasher = requestHasher;
        this.objectMapper = objectMapper;
        this.timestamps = timestamps;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public OrderView createOrder(String rawIdempotencyKey, CreateOrderRequest request) {
        String key = IdempotencyKeys.requireValid(rawIdempotencyKey);
        ValidatedOrder validated = validate(request);
        String requestHash = requestHasher.sha256(fingerprint(validated));
        try {
            return transactionTemplate.execute(status -> createInTransaction(key, requestHash, validated));
        } catch (DuplicateKeyException duplicate) {
            return replayCreate(key, requestHash, duplicate);
        }
    }

    public OrderView getOrder(String rawOrderId) {
        String orderId = OrderIds.normalize(rawOrderId);
        return orderRepository.findById(orderId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order was not found."));
    }

    private OrderView createInTransaction(String key, String requestHash, ValidatedOrder validated) {
        Instant now = timestamps.now();
        // Claim the idempotency key first. A competing transaction with the same key waits on
        // this PK insert, then fails with DuplicateKeyException after this transaction commits.
        idempotencyStore.reserveOrderCreate(key, requestHash, now);

        CatalogSnapshot catalog = catalogRepository.loadSnapshot();
        Map<String, CatalogItem> itemsById = catalog.items().stream()
                .collect(Collectors.toMap(CatalogItem::id, Function.identity()));
        List<PriceRequestLine> priceLines = new ArrayList<>();
        for (ValidatedLine line : validated.lines()) {
            CatalogItem item = itemsById.get(line.itemId());
            if (item == null || !item.active()) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "UNSUPPORTED_ITEM",
                        "One or more items are not available on the menu.", Map.of("itemId", line.itemId()));
            }
            if (!catalog.currency().equals(item.currency())) {
                throw new IllegalStateException("Catalogue item currency differs from shop currency: " + item.id());
            }
            if (line.quantity() > item.availableStock()) {
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("itemId", item.id());
                details.put("requestedQuantity", line.quantity());
                details.put("availableStock", item.availableStock());
                throw new ApiException(HttpStatus.CONFLICT, "INSUFFICIENT_STOCK",
                        "Requested quantity is not available.", details);
            }
            priceLines.add(new PriceRequestLine(line.itemId(), line.quantity()));
        }

        PriceBreakdown priced = pricingService.price(priceLines, catalog);
        String orderId = UUID.randomUUID().toString();
        String orderNumber = OrderRepository.orderNumber(orderRepository.nextOrderSequence());
        OrderRow row = new OrderRow(orderId, orderNumber, validated.customerName(), OrderStatus.PENDING_PAYMENT,
                catalog.currency(), priced.subtotalMinor(), priced.discountMinor(), priced.totalMinor(),
                now, null);
        orderRepository.insertOrder(row);
        orderRepository.insertLines(orderId, priced.lines());
        orderRepository.insertDiscounts(orderId, priced.discounts());

        OrderView response = new OrderView(orderId, orderNumber, row.customerName(), row.status(), row.currency(),
                priced.lines().stream().map(OrderService::toView).toList(),
                row.subtotalMinor(), row.discountMinor(), row.totalMinor(), row.createdAt(), null);
        idempotencyStore.complete(IdempotencyStore.ORDER_CREATE_SCOPE, key, HttpStatus.CREATED.value(),
                write(response));
        log.info("order_created orderId={} orderNumber={} totalMinor={}", orderId, orderNumber, row.totalMinor());
        return response;
    }

    /** Runs in autocommit after the losing transaction rolled back; reads the committed winner. */
    private OrderView replayCreate(String key, String requestHash, DuplicateKeyException duplicate) {
        IdempotencyRecord existing = idempotencyStore.find(IdempotencyStore.ORDER_CREATE_SCOPE, key).orElse(null);
        if (existing == null || existing.responseBody() == null) {
            throw duplicate; // A different unique constraint failed; never disguise it as a replay.
        }
        if (!existing.requestHash().equals(requestHash)) {
            throw idempotencyReuse();
        }
        try {
            OrderView replayed = objectMapper.readValue(existing.responseBody(), OrderView.class);
            log.info("order_idempotent_replay orderId={}", replayed.id());
            return replayed;
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Stored order response snapshot is unreadable", ex);
        }
    }

    public static ApiException idempotencyReuse() {
        return new ApiException(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_REUSED",
                "Key has already been used with a different request body.");
    }

    private String write(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Could not serialize response snapshot", ex);
        }
    }

    private static OrderLineView toView(PricedLine line) {
        return new OrderLineView(line.itemId(), line.name(), line.unitPriceMinor(), line.quantity(), line.lineTotalMinor());
    }

    private static ValidatedOrder validate(CreateOrderRequest request) {
        if (request == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "Request body is missing or is not valid JSON for this endpoint.");
        }
        Map<String, String> fields = new LinkedHashMap<>();
        String name = request.customerName() == null ? null : request.customerName().trim();
        if (name == null || name.isEmpty() || name.codePointCount(0, name.length()) > MAX_NAME_CODE_POINTS) {
            fields.put("customerName", "must contain between 1 and 80 visible characters after trimming");
        }
        List<ValidatedLine> lines = new ArrayList<>();
        if (request.items() == null || request.items().isEmpty()) {
            fields.put("items", "must contain at least one item");
        } else {
            Set<String> seen = new HashSet<>();
            for (int i = 0; i < request.items().size(); i++) {
                OrderItemRequest item = request.items().get(i);
                if (item == null) {
                    fields.put("items[" + i + "]", "must be an object with itemId and quantity");
                    continue;
                }
                if (item.itemId() == null || item.itemId().isBlank()) {
                    fields.put("items[" + i + "].itemId", "must not be blank");
                } else if (!seen.add(item.itemId())) {
                    fields.put("items[" + i + "].itemId", "must not repeat an item in the same order");
                }
                if (item.quantity() == null || item.quantity() < 1 || item.quantity() > MAX_QUANTITY) {
                    fields.put("items[" + i + "].quantity", "must be an integer between 1 and 20");
                }
                if (item.itemId() != null && !item.itemId().isBlank()
                        && item.quantity() != null && item.quantity() >= 1 && item.quantity() <= MAX_QUANTITY) {
                    lines.add(new ValidatedLine(item.itemId(), item.quantity()));
                }
            }
        }
        if (!fields.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_ERROR",
                    "Request validation failed.", Map.of("fields", fields));
        }
        return new ValidatedOrder(name, List.copyOf(lines));
    }

    /** Canonical semantic payload: customerName is trimmed and item order/duplicates do not matter. */
    private static Map<String, Object> fingerprint(ValidatedOrder validated) {
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("customerName", validated.customerName());
        List<Map<String, Object>> items = validated.lines().stream()
                .sorted(Comparator.comparing(ValidatedLine::itemId))
                .map(line -> {
                    Map<String, Object> canonicalLine = new LinkedHashMap<>();
                    canonicalLine.put("itemId", line.itemId());
                    canonicalLine.put("quantity", line.quantity());
                    return canonicalLine;
                })
                .toList();
        canonical.put("items", items);
        return canonical;
    }

    private record ValidatedOrder(String customerName, List<ValidatedLine> lines) {
    }

    private record ValidatedLine(String itemId, int quantity) {
    }
}
