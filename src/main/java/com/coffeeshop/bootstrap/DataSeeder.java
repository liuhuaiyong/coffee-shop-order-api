package com.coffeeshop.bootstrap;

import com.coffeeshop.common.Timestamps;
import com.coffeeshop.config.CoffeeProperties;
import com.coffeeshop.owner.PasswordHasher;
import java.time.Instant;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Idempotent local bootstrap. Catalogue rows and counters are inserted only when
 * missing, so restarting never restores stock or rewinds order numbers.
 */
@Component
public class DataSeeder implements ApplicationRunner {

    private final JdbcTemplate jdbc;
    private final CoffeeProperties properties;
    private final Timestamps timestamps;

    public DataSeeder(JdbcTemplate jdbc, CoffeeProperties properties, Timestamps timestamps) {
        this.jdbc = jdbc;
        this.properties = properties;
        this.timestamps = timestamps;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        ensureSeeded();
    }

    @Transactional
    public void ensureSeeded() {
        CoffeeProperties.Owner owner = properties.getOwner();
        if (owner.getUsername() == null || owner.getUsername().isBlank()
                || !PasswordHasher.isWellFormed(owner.getPasswordHash())) {
            throw new IllegalStateException("coffee.owner.username and a valid PBKDF2 coffee.owner.password-hash are required");
        }
        Instant now = timestamps.now();
        insertIfMissing("SELECT COUNT(*) FROM shop_settings WHERE id = 1",
                "INSERT INTO shop_settings(id, currency) VALUES (1, 'USD')");
        insertIfMissing("SELECT COUNT(*) FROM categories WHERE id = 'beverages'",
                "INSERT INTO categories(id, name, sort_order) VALUES ('beverages', 'Beverages', 1)");
        insertIfMissing("SELECT COUNT(*) FROM categories WHERE id = 'bakery'",
                "INSERT INTO categories(id, name, sort_order) VALUES ('bakery', 'Bakery', 2)");
        insertIfMissing("SELECT COUNT(*) FROM menu_items WHERE id = 'cappuccino'",
                "INSERT INTO menu_items(id, category_id, name, price_minor, currency, stock, active, sort_order) "
                        + "VALUES ('cappuccino', 'beverages', 'Cappuccino', 450, 'USD', 10, TRUE, 1)");
        insertIfMissing("SELECT COUNT(*) FROM menu_items WHERE id = 'croissant'",
                "INSERT INTO menu_items(id, category_id, name, price_minor, currency, stock, active, sort_order) "
                        + "VALUES ('croissant', 'bakery', 'Croissant', 350, 'USD', 8, TRUE, 2)");
        insertIfMissing("SELECT COUNT(*) FROM menu_items WHERE id = 'cookie'",
                "INSERT INTO menu_items(id, category_id, name, price_minor, currency, stock, active, sort_order) "
                        + "VALUES ('cookie', 'bakery', 'Cookie', 250, 'USD', 12, TRUE, 3)");
        insertIfMissing("SELECT COUNT(*) FROM combo_offers WHERE id = 'coffee-pastry'",
                "INSERT INTO combo_offers(id, name, first_item_id, second_item_id, bundle_price_minor, active, sort_order) "
                        + "VALUES ('coffee-pastry', 'Coffee and pastry', 'cappuccino', 'croissant', 700, TRUE, 1)");
        insertIfMissing("SELECT COUNT(*) FROM order_counters WHERE name = 'ORDER'",
                "INSERT INTO order_counters(name, last_value) VALUES ('ORDER', 1000)");

        int updated = jdbc.update("UPDATE owners SET password_hash = ?, enabled = TRUE WHERE username = ?",
                owner.getPasswordHash(), owner.getUsername());
        if (updated == 0) {
            jdbc.update("INSERT INTO owners(username, password_hash, enabled, created_at) VALUES (?, ?, TRUE, ?)",
                    owner.getUsername(), owner.getPasswordHash(), Timestamps.toDb(now));
        }
    }

    private void insertIfMissing(String countSql, String insertSql) {
        Integer count = jdbc.queryForObject(countSql, Integer.class);
        if (count == null || count == 0) {
            jdbc.update(insertSql);
        }
    }
}
