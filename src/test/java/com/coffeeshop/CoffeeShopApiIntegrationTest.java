package com.coffeeshop;

import static org.assertj.core.api.Assertions.assertThat;

import com.coffeeshop.bootstrap.DataSeeder;
import com.coffeeshop.order.CreateOrderRequest;
import com.coffeeshop.order.OrderItemRequest;
import com.coffeeshop.payment.MockPaymentRequest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class CoffeeShopApiIntegrationTest {

    private static final String OWNER_USERNAME = "owner";
    private static final String OWNER_PASSWORD = "coffee-owner-demo-2026";

    @LocalServerPort
    int port;

    @Autowired
    TestRestTemplate rest;

    @Autowired
    ObjectMapper objectMapper;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    DataSeeder dataSeeder;

    @BeforeEach
    void resetDatabase() {
        // Children first; this also restores stock and the order-number counter to seed values.
        for (String table : List.of("receipts", "order_discounts", "order_lines", "orders", "idempotency_keys",
                "order_counters", "combo_offers", "menu_items", "categories")) {
            jdbc.update("DELETE FROM " + table);
        }
        dataSeeder.ensureSeeded();
    }

    @Test
    void referenceOrderFlowsFromCreateThroughIdempotentPaymentsReceiptAndOwnerQueue() throws Exception {
        CreateOrderRequest body = new CreateOrderRequest("Alex", List.of(
                new OrderItemRequest("cappuccino", 2), new OrderItemRequest("croissant", 1)));
        String createKey = "it-golden-create";

        ResponseEntity<String> created = createOrder(createKey, body);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode order = json(created);
        String orderId = order.get("id").asText();
        String orderNumber = order.get("orderNumber").asText();
        assertThat(orderId).matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
        assertThat(orderNumber).matches("C-\\d+");
        assertThat(order.get("orderNumber").asText()).isEqualTo("C-1001");
        assertThat(order.get("customerName").asText()).isEqualTo("Alex");
        assertThat(order.get("status").asText()).isEqualTo("PENDING_PAYMENT");
        assertThat(order.get("currency").asText()).isEqualTo("USD");
        assertThat(order.get("subtotalMinor").asLong()).isEqualTo(1250);
        assertThat(order.get("discountMinor").asLong()).isEqualTo(100);
        assertThat(order.get("totalMinor").asLong()).isEqualTo(1150);
        assertThat(order.get("paidAt").isNull()).isTrue();
        assertThat(order.get("createdAt").asText()).matches("\\d{4}-\\d{2}-\\d{2}T.*Z");
        assertThat(order.get("lines")).hasSize(2);
        JsonNode cappuccino = order.get("lines").get(0);
        assertThat(cappuccino.get("itemId").asText()).isEqualTo("cappuccino");
        assertThat(cappuccino.get("name").asText()).isEqualTo("Cappuccino");
        assertThat(cappuccino.get("unitPriceMinor").asLong()).isEqualTo(450);
        assertThat(cappuccino.get("quantity").asInt()).isEqualTo(2);
        assertThat(cappuccino.get("lineTotalMinor").asLong()).isEqualTo(900);
        JsonNode croissant = order.get("lines").get(1);
        assertThat(croissant.get("itemId").asText()).isEqualTo("croissant");
        assertThat(croissant.get("unitPriceMinor").asLong()).isEqualTo(350);
        assertThat(croissant.get("lineTotalMinor").asLong()).isEqualTo(350);
        assertThat(stock("cappuccino")).isEqualTo(10);
        assertThat(stock("croissant")).isEqualTo(8);

        // A replay may differ in request-line order and surrounding customer whitespace, not in meaning.
        CreateOrderRequest equivalent = new CreateOrderRequest("  Alex  ", List.of(
                new OrderItemRequest("croissant", 1), new OrderItemRequest("cappuccino", 2)));
        ResponseEntity<String> replay = createOrder(createKey, equivalent);
        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(replay.getBody()).isEqualTo(created.getBody());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isEqualTo(1);

        CreateOrderRequest different = new CreateOrderRequest("Alex", List.of(new OrderItemRequest("cookie", 1)));
        assertError(createOrder(createKey, different), HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_REUSED");

        ResponseEntity<String> fetched = request(HttpMethod.GET, "/api/v1/orders/" + orderId.toUpperCase(), null, null, null);
        assertThat(fetched.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(fetched.getBody()).isEqualTo(created.getBody());
        assertError(request(HttpMethod.GET, "/api/v1/orders/not-a-uuid", null, null, null),
                HttpStatus.BAD_REQUEST, "INVALID_ORDER_ID");
        assertError(request(HttpMethod.GET, "/api/v1/orders/00000000-0000-0000-0000-000000000000", null, null, null),
                HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND");
        assertError(request(HttpMethod.GET, "/api/v1/orders/" + orderId + "/receipt", null, null, null),
                HttpStatus.CONFLICT, "ORDER_NOT_PAID");

        // Owner authentication and queue visibility before settlement.
        ResponseEntity<String> anonymous = request(HttpMethod.GET, "/api/v1/owner/orders", null, null, null);
        assertError(anonymous, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
        assertThat(anonymous.getHeaders().getFirst(HttpHeaders.WWW_AUTHENTICATE))
                .contains("Basic").contains("coffee-owner");
        assertError(request(HttpMethod.GET, "/api/v1/owner/orders", null, null, basic("owner", "wrong")),
                HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
        assertError(ownerRequest("/api/v1/owner/orders?status=PENDING_PAYMENT"),
                HttpStatus.BAD_REQUEST, "INVALID_STATUS_FILTER");
        ResponseEntity<String> queueBefore = ownerRequest("/api/v1/owner/orders");
        assertThat(queueBefore.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(json(queueBefore).get("orders")).isEmpty();
        assertThat(queueContains(orderId)).isFalse();

        // Decline uses no stock and creates no receipt. Its idempotency record survives later settlement.
        String declineKey = "it-golden-decline";
        assertError(pay(orderId, null, "DECLINE"), HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_REQUIRED");
        assertError(pay(orderId, "it-invalid-outcome", "approve"), HttpStatus.BAD_REQUEST, "INVALID_PAYMENT_OUTCOME");
        ResponseEntity<String> declined = pay(orderId, declineKey, "DECLINE");
        assertThat(declined.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(json(declined).get("outcome").asText()).isEqualTo("DECLINED");
        assertThat(json(declined).at("/order/status").asText()).isEqualTo("PENDING_PAYMENT");
        assertThat(json(declined).at("/order/paidAt").isNull()).isTrue();
        assertThat(stock("cappuccino")).isEqualTo(10);
        assertThat(stock("croissant")).isEqualTo(8);
        assertThat(pay(orderId, declineKey, "DECLINE").getBody()).isEqualTo(declined.getBody());
        assertError(pay(orderId, declineKey, "APPROVE"), HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_REUSED");

        String approveKey = "it-golden-approve";
        ResponseEntity<String> approved = pay(orderId, approveKey, "APPROVE");
        assertThat(approved.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode approvedBody = json(approved);
        assertThat(approvedBody.get("outcome").asText()).isEqualTo("APPROVED");
        JsonNode paid = approvedBody.get("order");
        assertThat(paid.get("status").asText()).isEqualTo("PAID");
        assertThat(paid.get("paidAt").asText()).matches("\\d{4}-\\d{2}-\\d{2}T.*Z");
        assertThat(paid.get("totalMinor").asLong()).isEqualTo(1150);
        assertThat(paid.get("id").asText()).isEqualTo(orderId);
        assertThat(stock("cappuccino")).isEqualTo(8);
        assertThat(stock("croissant")).isEqualTo(7);

        // Same-key replay and a new-key approve on a PAID order both return the identical paid snapshot, with no extra stock movement.
        assertThat(pay(orderId, approveKey, "APPROVE").getBody()).isEqualTo(approved.getBody());
        ResponseEntity<String> secondApprove = pay(orderId, "it-golden-approve-second-key", "APPROVE");
        assertThat(secondApprove.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(secondApprove.getBody()).isEqualTo(approved.getBody());
        assertThat(stock("cappuccino")).isEqualTo(8);
        assertThat(stock("croissant")).isEqualTo(7);
        assertError(pay(orderId, "it-golden-decline-after-paid", "DECLINE"),
                HttpStatus.CONFLICT, "ORDER_ALREADY_PAID");
        assertThat(pay(orderId, declineKey, "DECLINE").getBody()).isEqualTo(declined.getBody());

        ResponseEntity<String> receipt = request(HttpMethod.GET, "/api/v1/orders/" + orderId + "/receipt", null, null, null);
        assertThat(receipt.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode receiptBody = json(receipt);
        assertThat(receiptBody.get("orderNumber").asText()).isEqualTo(orderNumber);
        assertThat(receiptBody.get("customerName").asText()).isEqualTo("Alex");
        assertThat(receiptBody.get("currency").asText()).isEqualTo("USD");
        assertThat(receiptBody.get("paidAt").asText()).isEqualTo(paid.get("paidAt").asText());
        assertThat(receiptBody.get("totalMinor").asLong()).isEqualTo(1150);
        assertThat(receiptBody.get("lines")).isEqualTo(paid.get("lines"));

        assertThat(queueContains(orderId)).isTrue();
        JsonNode queued = queueOrder(orderId);
        assertThat(queued).isEqualTo(paid);
        ResponseEntity<String> fetchedPaid = request(HttpMethod.GET, "/api/v1/orders/" + orderId, null, null, null);
        assertThat(json(fetchedPaid)).isEqualTo(paid);
    }

    @Test
    void insufficientStockRollsBackEarlierDecrementsAndTheFailedAttemptDoesNotBurnItsIdempotencyKey() throws Exception {
        String drainKey = "it-rollback-drain";
        ResponseEntity<String> drain = createOrder(drainKey, new CreateOrderRequest("Drain", List.of(
                new OrderItemRequest("croissant", 8))));
        assertThat(drain.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String drainId = json(drain).get("id").asText();

        String rollbackKey = "it-rollback-mixed";
        ResponseEntity<String> mixed = createOrder(rollbackKey, new CreateOrderRequest("Rollback", List.of(
                new OrderItemRequest("cappuccino", 1), new OrderItemRequest("croissant", 1))));
        assertThat(mixed.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String mixedId = json(mixed).get("id").asText();
        assertThat(json(mixed).get("totalMinor").asLong()).isEqualTo(700);
        assertThat(json(mixed).get("discountMinor").asLong()).isEqualTo(100);

        assertThat(pay(drainId, "it-rollback-drain-pay", "APPROVE").getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(stock("cappuccino")).isEqualTo(10);
        assertThat(stock("croissant")).isZero();

        String mixedPayKey = "it-rollback-mixed-pay";
        JsonNode failure = assertError(pay(mixedId, mixedPayKey, "APPROVE"), HttpStatus.CONFLICT, "INSUFFICIENT_STOCK");
        assertThat(failure.at("/details/itemId").asText()).isEqualTo("croissant");
        assertThat(failure.at("/details/requestedQuantity").asInt()).isEqualTo(1);
        assertThat(failure.at("/details/availableStock").asInt()).isZero();
        // cappuccino sorts first and its decrement succeeded before croissant failed; the whole payment rolled back.
        assertThat(stock("cappuccino")).isEqualTo(10);
        assertThat(stock("croissant")).isZero();
        assertThat(json(request(HttpMethod.GET, "/api/v1/orders/" + mixedId, null, null, null)).get("status").asText())
                .isEqualTo("PENDING_PAYMENT");
        assertError(request(HttpMethod.GET, "/api/v1/orders/" + mixedId + "/receipt", null, null, null),
                HttpStatus.CONFLICT, "ORDER_NOT_PAID");
        assertThat(queueContains(mixedId)).isFalse();

        // Once stock is replenished, retrying with the same key is a new attempt (the failure was never stored as success).
        jdbc.update("UPDATE menu_items SET stock = ? WHERE id = ?", 5, "croissant");
        ResponseEntity<String> retry = pay(mixedId, mixedPayKey, "APPROVE");
        assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(json(retry).at("/order/status").asText()).isEqualTo("PAID");
        assertThat(stock("cappuccino")).isEqualTo(9);
        assertThat(stock("croissant")).isEqualTo(4);
        assertThat(queueContains(mixedId)).isTrue();
    }

    @Test
    void concurrentApprovalsForTheLastUnitAllowExactlyOneSettlement() throws Exception {
        jdbc.update("UPDATE menu_items SET stock = 1 WHERE id = 'cappuccino'");
        ResponseEntity<String> first = createOrder("it-race-first", new CreateOrderRequest("First", List.of(
                new OrderItemRequest("cappuccino", 1))));
        ResponseEntity<String> second = createOrder("it-race-second", new CreateOrderRequest("Second", List.of(
                new OrderItemRequest("cappuccino", 1))));
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String firstId = json(first).get("id").asText();
        String secondId = json(second).get("id").asText();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch go = new CountDownLatch(1);
            Future<ResponseEntity<String>> f1 = pool.submit(racingPayment(firstId, "it-race-pay-first", ready, go));
            Future<ResponseEntity<String>> f2 = pool.submit(racingPayment(secondId, "it-race-pay-second", ready, go));
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            ResponseEntity<String> r1 = f1.get(30, TimeUnit.SECONDS);
            ResponseEntity<String> r2 = f2.get(30, TimeUnit.SECONDS);

            List<Integer> statuses = List.of(r1.getStatusCodeValue(), r2.getStatusCodeValue());
            assertThat(statuses).containsExactlyInAnyOrder(200, 409);
            ResponseEntity<String> winner = r1.getStatusCode() == HttpStatus.OK ? r1 : r2;
            ResponseEntity<String> loser = r1.getStatusCode() == HttpStatus.OK ? r2 : r1;
            JsonNode winningOrder = json(winner).get("order");
            assertThat(winningOrder.get("status").asText()).isEqualTo("PAID");
            assertError(loser, HttpStatus.CONFLICT, "INSUFFICIENT_STOCK");
            assertThat(stock("cappuccino")).isZero();

            String winnerId = winningOrder.get("id").asText();
            String loserId = winnerId.equals(firstId) ? secondId : firstId;
            ResponseEntity<String> winnerReceipt = request(HttpMethod.GET, "/api/v1/orders/" + winnerId + "/receipt", null, null, null);
            assertThat(winnerReceipt.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(json(winnerReceipt).get("paidAt").asText()).isEqualTo(winningOrder.get("paidAt").asText());
            assertError(request(HttpMethod.GET, "/api/v1/orders/" + loserId + "/receipt", null, null, null),
                    HttpStatus.CONFLICT, "ORDER_NOT_PAID");
            assertThat(queueContains(winnerId)).isTrue();
            assertThat(queueContains(loserId)).isFalse();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM receipts", Integer.class)).isEqualTo(1);
            assertThat(json(request(HttpMethod.GET, "/api/v1/orders/" + winnerId, null, null, null))).isEqualTo(winningOrder);
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void concurrentCreateWithTheSameKeyProducesOneOrderAndOneStableResponse() throws Exception {
        CreateOrderRequest body = new CreateOrderRequest("One Winner", List.of(new OrderItemRequest("cookie", 2)));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch go = new CountDownLatch(1);
            Future<ResponseEntity<String>> f1 = pool.submit(racingCreate(body, ready, go));
            Future<ResponseEntity<String>> f2 = pool.submit(racingCreate(body, ready, go));
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            ResponseEntity<String> r1 = f1.get(30, TimeUnit.SECONDS);
            ResponseEntity<String> r2 = f2.get(30, TimeUnit.SECONDS);

            assertThat(List.of(r1.getStatusCodeValue(), r2.getStatusCodeValue())).containsOnly(201);
            assertThat(r1.getBody()).isEqualTo(r2.getBody());
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM idempotency_keys WHERE scope = 'ORDER_CREATE'", Integer.class))
                    .isEqualTo(1);
            assertThat(json(r1).get("totalMinor").asLong()).isEqualTo(500);
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void validationAndTransportErrorsUseStableCodes() throws Exception {
        String key = "it-errors-key";
        assertError(request(HttpMethod.POST, "/api/v1/orders", toJson(new CreateOrderRequest("A", List.of(
                new OrderItemRequest("cookie", 1)))), null, null), HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_REQUIRED");
        assertError(request(HttpMethod.POST, "/api/v1/orders", toJson(new CreateOrderRequest("A", List.of(
                new OrderItemRequest("cookie", 1)))), "short", null), HttpStatus.BAD_REQUEST, "INVALID_IDEMPOTENCY_KEY");
        assertError(request(HttpMethod.POST, "/api/v1/orders", "{\"customerName\":\"A\",\"items\":[", key, null),
                HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST");
        assertError(request(HttpMethod.POST, "/api/v1/orders", "{\"customerName\":\"A\",\"items\":[],\"extra\":1}", key, null),
                HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST");
        assertError(request(HttpMethod.POST, "/api/v1/orders",
                "{\"customerName\":\"A\",\"items\":[{\"itemId\":\"cookie\",\"quantity\":true}]}", key, null),
                HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST");

        JsonNode validation = assertError(request(HttpMethod.POST, "/api/v1/orders",
                toJson(new CreateOrderRequest("A", List.of(new OrderItemRequest("cookie", 0)))), key, null),
                HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_ERROR");
        assertThat(validation.at("/details/fields/items[0].quantity").asText()).isNotBlank();
        assertError(request(HttpMethod.POST, "/api/v1/orders", toJson(new CreateOrderRequest("   ", List.of(
                new OrderItemRequest("cookie", 1)))), key, null), HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_ERROR");
        assertError(request(HttpMethod.POST, "/api/v1/orders", toJson(new CreateOrderRequest("A", List.of(
                new OrderItemRequest("cookie", 1), new OrderItemRequest("cookie", 2)))), key, null),
                HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_ERROR");
        assertError(request(HttpMethod.POST, "/api/v1/orders", toJson(new CreateOrderRequest("A", List.of(
                new OrderItemRequest("espresso", 1)))), key, null), HttpStatus.UNPROCESSABLE_ENTITY, "UNSUPPORTED_ITEM");

        assertError(request(HttpMethod.GET, "/api/v1/not-a-route", null, null, null), HttpStatus.NOT_FOUND, "NOT_FOUND");
        assertError(request(HttpMethod.DELETE, "/api/v1/menu", null, null, null), HttpStatus.METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED");
        assertError(request(HttpMethod.GET, "/api/v1/orders/not-a-uuid/receipt", null, null, null),
                HttpStatus.BAD_REQUEST, "INVALID_ORDER_ID");

        ResponseEntity<String> menu = request(HttpMethod.GET, "/api/v1/menu", null, null, null);
        assertThat(menu.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode menuBody = json(menu);
        assertThat(menuBody.get("currency").asText()).isEqualTo("USD");
        assertThat(menuBody.get("items")).hasSize(3);
        assertThat(menuBody.at("/comboOffers/0/id").asText()).isEqualTo("coffee-pastry");
        assertThat(menuBody.at("/comboOffers/0/bundlePriceMinor").asLong()).isEqualTo(700);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isZero();
    }

    private Callable<ResponseEntity<String>> racingPayment(String orderId, String key, CountDownLatch ready, CountDownLatch go) {
        return () -> {
            ready.countDown();
            if (!go.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("race start latch timed out");
            }
            return pay(orderId, key, "APPROVE");
        };
    }

    private Callable<ResponseEntity<String>> racingCreate(CreateOrderRequest body, CountDownLatch ready, CountDownLatch go) {
        return () -> {
            ready.countDown();
            if (!go.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("race start latch timed out");
            }
            return createOrder("it-race-create", body);
        };
    }

    private ResponseEntity<String> createOrder(String key, CreateOrderRequest body) throws Exception {
        return request(HttpMethod.POST, "/api/v1/orders", toJson(body), key, null);
    }

    private ResponseEntity<String> pay(String orderId, String key, String outcome) {
        try {
            return request(HttpMethod.POST, "/api/v1/orders/" + orderId + "/payments/mock",
                    toJson(new MockPaymentRequest(outcome)), key, null);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private ResponseEntity<String> ownerRequest(String path) {
        return request(HttpMethod.GET, path, null, null, basic(OWNER_USERNAME, OWNER_PASSWORD));
    }

    private ResponseEntity<String> request(HttpMethod method, String path, String json, String idempotencyKey, String authorization) {
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        if (json != null) {
            headers.setContentType(MediaType.APPLICATION_JSON);
        }
        if (idempotencyKey != null) {
            headers.set("Idempotency-Key", idempotencyKey);
        }
        if (authorization != null) {
            headers.set(HttpHeaders.AUTHORIZATION, authorization);
        }
        return rest.exchange("http://127.0.0.1:" + port + path, method, new HttpEntity<>(json, headers), String.class);
    }

    private int stock(String itemId) {
        JsonNode menu = json(request(HttpMethod.GET, "/api/v1/menu", null, null, null));
        for (JsonNode item : menu.get("items")) {
            if (item.get("id").asText().equals(itemId)) {
                return item.get("availableStock").asInt();
            }
        }
        throw new AssertionError("Menu item not found: " + itemId);
    }

    private boolean queueContains(String orderId) {
        ResponseEntity<String> queue = ownerRequest("/api/v1/owner/orders");
        assertThat(queue.getStatusCode()).isEqualTo(HttpStatus.OK);
        for (JsonNode order : json(queue).get("orders")) {
            if (order.get("id").asText().equals(orderId)) {
                return true;
            }
        }
        return false;
    }

    private JsonNode queueOrder(String orderId) {
        ResponseEntity<String> queue = ownerRequest("/api/v1/owner/orders");
        assertThat(queue.getStatusCode()).isEqualTo(HttpStatus.OK);
        for (JsonNode order : json(queue).get("orders")) {
            if (order.get("id").asText().equals(orderId)) {
                return order;
            }
        }
        throw new AssertionError("Paid order not found in owner queue: " + orderId);
    }

    private JsonNode assertError(ResponseEntity<String> response, HttpStatus status, String code) throws Exception {
        assertThat(response.getStatusCode()).as("HTTP status, body=%s", response.getBody()).isEqualTo(status);
        JsonNode body = json(response);
        assertThat(body.path("code").asText()).as("error code, body=%s", response.getBody()).isEqualTo(code);
        assertThat(body.path("message").asText()).isNotBlank();
        return body;
    }

    private JsonNode json(ResponseEntity<String> response) {
        try {
            return objectMapper.readTree(response.getBody());
        } catch (Exception ex) {
            throw new IllegalStateException("Response was not JSON: " + response.getBody(), ex);
        }
    }

    private String toJson(Object value) throws Exception {
        return objectMapper.writeValueAsString(value);
    }

    private static String basic(String username, String password) {
        return "Basic " + Base64.getEncoder().encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));
    }
}
