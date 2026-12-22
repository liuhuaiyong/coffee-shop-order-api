package com.coffeeshop.idempotency;

import com.coffeeshop.common.Timestamps;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Durable idempotency records are written in the same transaction as the state
 * change they describe. A failed request therefore leaves no key behind.
 */
@Component
public class IdempotencyStore {

    public static final String ORDER_CREATE_SCOPE = "ORDER_CREATE";

    private final JdbcTemplate jdbc;

    public IdempotencyStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<IdempotencyRecord> find(String scope, String key) {
        List<IdempotencyRecord> rows = jdbc.query(
                "SELECT request_hash, response_status, response_body FROM idempotency_keys "
                        + "WHERE scope = ? AND idem_key = ?",
                (rs, row) -> map(rs), scope, key);
        return rows.stream().findFirst();
    }

    /** Claims the key at the start of order creation so a concurrent duplicate blocks on the PK. */
    public void reserveOrderCreate(String key, String requestHash, Instant now) {
        jdbc.update("INSERT INTO idempotency_keys(scope, idem_key, request_hash, created_at) VALUES (?, ?, ?, ?)",
                ORDER_CREATE_SCOPE, key, requestHash, Timestamps.toDb(now));
    }

    public void complete(String scope, String key, int responseStatus, String responseBody) {
        int updated = jdbc.update(
                "UPDATE idempotency_keys SET response_status = ?, response_body = ? WHERE scope = ? AND idem_key = ?",
                responseStatus, responseBody, scope, key);
        if (updated != 1) {
            throw new IllegalStateException("Idempotency reservation is missing for scope " + scope);
        }
    }

    /** Payment transactions already hold the order row lock, so they insert the final record once. */
    public void insertCompleted(String scope, String key, String requestHash, int responseStatus,
                                String responseBody, Instant now) {
        jdbc.update("INSERT INTO idempotency_keys(scope, idem_key, request_hash, response_status, response_body, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?)",
                scope, key, requestHash, responseStatus, responseBody, Timestamps.toDb(now));
    }

    public static String paymentScope(String orderId) {
        return "PAYMENT:" + orderId;
    }

    private static IdempotencyRecord map(ResultSet rs) throws SQLException {
        int status = rs.getInt("response_status");
        Integer nullableStatus = rs.wasNull() ? null : status;
        return new IdempotencyRecord(rs.getString("request_hash"), nullableStatus, rs.getString("response_body"));
    }
}
