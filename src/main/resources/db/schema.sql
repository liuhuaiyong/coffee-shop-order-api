-- Coffee Shop Order and Checkout: H2 2.2 schema.
-- Money is stored as BIGINT minor units. Timestamps are UTC values in TIMESTAMP(6).

CREATE TABLE IF NOT EXISTS shop_settings (
    id INT NOT NULL,
    currency VARCHAR(3) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT chk_shop_currency CHECK (CHAR_LENGTH(currency) = 3)
);

CREATE TABLE IF NOT EXISTS categories (
    id VARCHAR(64) NOT NULL,
    name VARCHAR(120) NOT NULL,
    sort_order INT NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);

CREATE TABLE IF NOT EXISTS menu_items (
    id VARCHAR(64) NOT NULL,
    category_id VARCHAR(64) NOT NULL,
    name VARCHAR(160) NOT NULL,
    price_minor BIGINT NOT NULL,
    currency VARCHAR(3) NOT NULL,
    stock INT NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    sort_order INT NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT fk_menu_items_category FOREIGN KEY (category_id) REFERENCES categories(id),
    CONSTRAINT chk_menu_item_price CHECK (price_minor >= 0),
    CONSTRAINT chk_menu_item_stock CHECK (stock >= 0),
    CONSTRAINT chk_menu_item_currency CHECK (CHAR_LENGTH(currency) = 3)
);

CREATE TABLE IF NOT EXISTS combo_offers (
    id VARCHAR(64) NOT NULL,
    name VARCHAR(160) NOT NULL,
    first_item_id VARCHAR(64) NOT NULL,
    second_item_id VARCHAR(64) NOT NULL,
    bundle_price_minor BIGINT NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    sort_order INT NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT fk_offer_first_item FOREIGN KEY (first_item_id) REFERENCES menu_items(id),
    CONSTRAINT fk_offer_second_item FOREIGN KEY (second_item_id) REFERENCES menu_items(id),
    CONSTRAINT chk_offer_bundle_price CHECK (bundle_price_minor >= 0)
);

CREATE TABLE IF NOT EXISTS orders (
    id VARCHAR(36) NOT NULL,
    order_number VARCHAR(32) NOT NULL,
    customer_name VARCHAR(200) NOT NULL,
    status VARCHAR(24) NOT NULL,
    currency VARCHAR(3) NOT NULL,
    subtotal_minor BIGINT NOT NULL,
    discount_minor BIGINT NOT NULL,
    total_minor BIGINT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    paid_at TIMESTAMP(6),
    PRIMARY KEY (id),
    CONSTRAINT uq_orders_order_number UNIQUE (order_number),
    CONSTRAINT chk_orders_status CHECK (status IN ('PENDING_PAYMENT', 'PAID')),
    CONSTRAINT chk_orders_paid_at CHECK (
        (status = 'PENDING_PAYMENT' AND paid_at IS NULL)
        OR (status = 'PAID' AND paid_at IS NOT NULL)
    ),
    CONSTRAINT chk_orders_subtotal CHECK (subtotal_minor >= 0),
    CONSTRAINT chk_orders_discount CHECK (discount_minor >= 0),
    CONSTRAINT chk_orders_total CHECK (
        total_minor >= 0 AND total_minor = subtotal_minor - discount_minor
    ),
    CONSTRAINT chk_orders_currency CHECK (CHAR_LENGTH(currency) = 3)
);

CREATE TABLE IF NOT EXISTS order_lines (
    order_id VARCHAR(36) NOT NULL,
    line_no INT NOT NULL,
    item_id VARCHAR(64) NOT NULL,
    item_name VARCHAR(160) NOT NULL,
    unit_price_minor BIGINT NOT NULL,
    quantity INT NOT NULL,
    line_total_minor BIGINT NOT NULL,
    PRIMARY KEY (order_id, line_no),
    CONSTRAINT fk_order_lines_order FOREIGN KEY (order_id) REFERENCES orders(id) ON DELETE CASCADE,
    CONSTRAINT chk_order_lines_line_no CHECK (line_no >= 1),
    CONSTRAINT chk_order_lines_unit_price CHECK (unit_price_minor >= 0),
    CONSTRAINT chk_order_lines_quantity CHECK (quantity >= 1),
    CONSTRAINT chk_order_lines_total CHECK (line_total_minor = unit_price_minor * quantity)
);

CREATE TABLE IF NOT EXISTS order_discounts (
    order_id VARCHAR(36) NOT NULL,
    discount_no INT NOT NULL,
    offer_id VARCHAR(64) NOT NULL,
    offer_name VARCHAR(160) NOT NULL,
    bundle_count INT NOT NULL,
    unit_discount_minor BIGINT NOT NULL,
    discount_minor BIGINT NOT NULL,
    PRIMARY KEY (order_id, discount_no),
    CONSTRAINT fk_order_discounts_order FOREIGN KEY (order_id) REFERENCES orders(id) ON DELETE CASCADE,
    CONSTRAINT chk_order_discounts_no CHECK (discount_no >= 1),
    CONSTRAINT chk_order_discounts_bundles CHECK (bundle_count >= 1 AND unit_discount_minor >= 1),
    CONSTRAINT chk_order_discounts_total CHECK (discount_minor = bundle_count * unit_discount_minor)
);

CREATE TABLE IF NOT EXISTS receipts (
    order_id VARCHAR(36) NOT NULL,
    issued_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (order_id),
    CONSTRAINT fk_receipts_order FOREIGN KEY (order_id) REFERENCES orders(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS idempotency_keys (
    scope VARCHAR(80) NOT NULL,
    idem_key VARCHAR(128) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    response_status INT,
    response_body CLOB,
    created_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (scope, idem_key),
    CONSTRAINT chk_idem_status CHECK (response_status IS NULL OR response_status BETWEEN 100 AND 599),
    CONSTRAINT chk_idem_completeness CHECK (
        (response_status IS NULL AND response_body IS NULL)
        OR (response_status IS NOT NULL AND response_body IS NOT NULL)
    )
);

CREATE TABLE IF NOT EXISTS owners (
    username VARCHAR(80) NOT NULL,
    password_hash VARCHAR(512) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (username)
);

CREATE TABLE IF NOT EXISTS order_counters (
    name VARCHAR(32) NOT NULL,
    last_value BIGINT NOT NULL,
    PRIMARY KEY (name),
    CONSTRAINT chk_counter_name CHECK (name = 'ORDER'),
    CONSTRAINT chk_counter_nonnegative CHECK (last_value >= 0)
);

CREATE INDEX IF NOT EXISTS idx_orders_paid_queue ON orders(status, paid_at, order_number);
