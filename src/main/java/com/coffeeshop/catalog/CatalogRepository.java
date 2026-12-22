package com.coffeeshop.catalog;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class CatalogRepository {

    private final JdbcTemplate jdbc;

    public CatalogRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public CatalogSnapshot loadSnapshot() {
        String currency = jdbc.queryForObject("SELECT currency FROM shop_settings WHERE id = 1", String.class);
        List<CategoryView> categories = jdbc.query(
                "SELECT id, name FROM categories ORDER BY sort_order, id",
                (rs, row) -> new CategoryView(rs.getString("id"), rs.getString("name")));
        List<CatalogItem> items = jdbc.query(
                "SELECT id, category_id, name, price_minor, currency, stock, active "
                        + "FROM menu_items ORDER BY sort_order, id",
                (rs, row) -> new CatalogItem(
                        rs.getString("id"), rs.getString("category_id"), rs.getString("name"),
                        rs.getLong("price_minor"), rs.getString("currency"),
                        rs.getInt("stock"), rs.getBoolean("active")));
        List<CatalogOffer> offers = jdbc.query(
                "SELECT id, name, first_item_id, second_item_id, bundle_price_minor, active "
                        + "FROM combo_offers WHERE active = TRUE ORDER BY sort_order, id",
                (rs, row) -> new CatalogOffer(
                        rs.getString("id"), rs.getString("name"),
                        rs.getString("first_item_id"), rs.getString("second_item_id"),
                        rs.getLong("bundle_price_minor"), rs.getBoolean("active")));
        return new CatalogSnapshot(currency, categories, items, offers);
    }

    /** Atomic conditional decrement. The database, not a prior read, decides availability. */
    public int decrementIfAvailable(String itemId, int quantity) {
        return jdbc.update(
                "UPDATE menu_items SET stock = stock - ? WHERE id = ? AND active = TRUE AND stock >= ?",
                quantity, itemId, quantity);
    }

    public int availableStock(String itemId) {
        List<Integer> stocks = jdbc.query(
                "SELECT stock FROM menu_items WHERE id = ?",
                (rs, row) -> rs.getInt("stock"), itemId);
        return stocks.isEmpty() ? 0 : stocks.get(0);
    }

}
