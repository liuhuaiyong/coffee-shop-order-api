package com.coffeeshop.order;

import com.coffeeshop.catalog.CatalogSnapshot;
import com.coffeeshop.common.Timestamps;
import com.coffeeshop.pricing.DiscountAllocation;
import com.coffeeshop.pricing.PricedLine;
import com.coffeeshop.receipt.ReceiptView;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class OrderRepository {

    private static final String ORDER_COLUMNS =
            "id, order_number, customer_name, status, currency, subtotal_minor, discount_minor, total_minor, created_at, paid_at";
    private static final String LINE_COLUMNS =
            "order_id, line_no, item_id, item_name, unit_price_minor, quantity, line_total_minor";

    private final JdbcTemplate jdbc;

    public OrderRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long nextOrderSequence() {
        int updated = jdbc.update("UPDATE order_counters SET last_value = last_value + 1 WHERE name = 'ORDER'");
        if (updated != 1) {
            throw new IllegalStateException("ORDER counter is not seeded");
        }
        Long next = jdbc.queryForObject("SELECT last_value FROM order_counters WHERE name = 'ORDER'", Long.class);
        if (next == null) {
            throw new IllegalStateException("ORDER counter is missing");
        }
        return next;
    }

    public void insertOrder(OrderRow row) {
        jdbc.update("INSERT INTO orders(id, order_number, customer_name, status, currency, subtotal_minor, "
                        + "discount_minor, total_minor, created_at, paid_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                row.id(), row.orderNumber(), row.customerName(), row.status().name(), row.currency(),
                row.subtotalMinor(), row.discountMinor(), row.totalMinor(),
                Timestamps.toDb(row.createdAt()), Timestamps.toDb(row.paidAt()));
    }

    public void insertLines(String orderId, List<PricedLine> lines) {
        List<Object[]> args = new ArrayList<>();
        int lineNo = 1;
        for (PricedLine line : lines) {
            args.add(new Object[]{orderId, lineNo++, line.itemId(), line.name(), line.unitPriceMinor(),
                    line.quantity(), line.lineTotalMinor()});
        }
        jdbc.batchUpdate("INSERT INTO order_lines(" + LINE_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?)", args);
    }

    public void insertDiscounts(String orderId, List<DiscountAllocation> discounts) {
        List<Object[]> args = new ArrayList<>();
        int discountNo = 1;
        for (DiscountAllocation discount : discounts) {
            args.add(new Object[]{orderId, discountNo++, discount.offerId(), discount.offerName(),
                    discount.bundleCount(), discount.unitDiscountMinor(), discount.discountMinor()});
        }
        if (!args.isEmpty()) {
            jdbc.batchUpdate("INSERT INTO order_discounts(order_id, discount_no, offer_id, offer_name, "
                    + "bundle_count, unit_discount_minor, discount_minor) VALUES (?, ?, ?, ?, ?, ?, ?)", args);
        }
    }

    /** Locks the aggregate row until the surrounding payment transaction commits or rolls back. */
    public Optional<OrderRow> lockById(String orderId) {
        List<OrderRow> rows = jdbc.query(
                "SELECT " + ORDER_COLUMNS + " FROM orders WHERE id = ? FOR UPDATE",
                (rs, row) -> mapRow(rs), orderId);
        return rows.stream().findFirst();
    }

    public Optional<OrderRow> findRow(String orderId) {
        List<OrderRow> rows = jdbc.query(
                "SELECT " + ORDER_COLUMNS + " FROM orders WHERE id = ?",
                (rs, row) -> mapRow(rs), orderId);
        return rows.stream().findFirst();
    }

    public Optional<OrderView> findById(String orderId) {
        return findRow(orderId).map(row -> toView(row, loadLines(orderId)));
    }

    public List<OrderLineView> loadLines(String orderId) {
        return jdbc.query("SELECT item_id, item_name, unit_price_minor, quantity, line_total_minor "
                        + "FROM order_lines WHERE order_id = ? ORDER BY line_no",
                (rs, row) -> new OrderLineView(rs.getString("item_id"), rs.getString("item_name"),
                        rs.getLong("unit_price_minor"), rs.getInt("quantity"), rs.getLong("line_total_minor")),
                orderId);
    }

    public List<OrderView> findPaidOrders() {
        // paid_at was recorded in the same transaction as the PAID transition, and order_number is unique.
        List<OrderRow> rows = jdbc.query(
                "SELECT " + ORDER_COLUMNS + " FROM orders WHERE status = 'PAID' ORDER BY paid_at ASC, order_number ASC",
                (rs, row) -> mapRow(rs));
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<String, List<OrderLineView>> linesByOrder = new LinkedHashMap<>();
        for (OrderRow row : rows) {
            linesByOrder.put(row.id(), new ArrayList<>());
        }
        String placeholders = String.join(", ", Collections.nCopies(rows.size(), "?"));
        Object[] ids = rows.stream().map(OrderRow::id).toArray();
        jdbc.query("SELECT order_id, item_id, item_name, unit_price_minor, quantity, line_total_minor "
                        + "FROM order_lines WHERE order_id IN (" + placeholders + ") ORDER BY order_id, line_no",
                rs -> {
                    List<OrderLineView> lines = linesByOrder.get(rs.getString("order_id"));
                    if (lines != null) {
                        lines.add(new OrderLineView(rs.getString("item_id"), rs.getString("item_name"),
                                rs.getLong("unit_price_minor"), rs.getInt("quantity"), rs.getLong("line_total_minor")));
                    }
                }, ids);
        return rows.stream().map(row -> toView(row, linesByOrder.get(row.id()))).toList();
    }

    public int markPaid(String orderId, Instant paidAt) {
        return jdbc.update("UPDATE orders SET status = 'PAID', paid_at = ? WHERE id = ? AND status = 'PENDING_PAYMENT'",
                Timestamps.toDb(paidAt), orderId);
    }

    public void insertReceipt(String orderId, Instant issuedAt) {
        // order_id is the receipt primary key: a second receipt for the same order is impossible.
        jdbc.update("INSERT INTO receipts(order_id, issued_at) VALUES (?, ?)", orderId, Timestamps.toDb(issuedAt));
    }

    public Optional<ReceiptView> findReceipt(String orderId) {
        List<ReceiptView> rows = jdbc.query(
                "SELECT o.order_number, o.customer_name, o.currency, o.subtotal_minor, o.discount_minor, "
                        + "o.total_minor, o.paid_at FROM receipts r JOIN orders o ON o.id = r.order_id "
                        + "WHERE r.order_id = ? AND o.status = 'PAID'",
                (rs, row) -> new ReceiptView(rs.getString("order_number"), rs.getString("customer_name"),
                        rs.getString("currency"), List.of(), rs.getLong("subtotal_minor"),
                        rs.getLong("discount_minor"), rs.getLong("total_minor"),
                        Timestamps.fromDb(rs.getObject("paid_at", LocalDateTime.class))),
                orderId);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        ReceiptView header = rows.get(0);
        return Optional.of(new ReceiptView(header.orderNumber(), header.customerName(), header.currency(),
                loadLines(orderId), header.subtotalMinor(), header.discountMinor(), header.totalMinor(), header.paidAt()));
    }

    public static String orderNumber(long sequence) {
        return "C-" + sequence;
    }

    private static OrderRow mapRow(ResultSet rs) throws SQLException {
        return new OrderRow(
                rs.getString("id"),
                rs.getString("order_number"),
                rs.getString("customer_name"),
                OrderStatus.valueOf(rs.getString("status")),
                rs.getString("currency"),
                rs.getLong("subtotal_minor"),
                rs.getLong("discount_minor"),
                rs.getLong("total_minor"),
                Timestamps.fromDb(rs.getObject("created_at", LocalDateTime.class)),
                Timestamps.fromDb(rs.getObject("paid_at", LocalDateTime.class)));
    }

    private static OrderView toView(OrderRow row, List<OrderLineView> lines) {
        return new OrderView(row.id(), row.orderNumber(), row.customerName(), row.status(), row.currency(),
                List.copyOf(lines), row.subtotalMinor(), row.discountMinor(), row.totalMinor(),
                row.createdAt(), row.paidAt());
    }
}
