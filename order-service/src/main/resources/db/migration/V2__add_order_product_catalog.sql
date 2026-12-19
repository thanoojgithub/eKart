CREATE TABLE product_catalog (
    sku VARCHAR(64) PRIMARY KEY,
    unit_price NUMERIC(8, 2) NOT NULL CHECK (unit_price > 0),
    currency CHAR(3) NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    active BOOLEAN NOT NULL DEFAULT true,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

INSERT INTO product_catalog (sku, unit_price, currency) VALUES
    ('SKU-001', 12.50, 'USD'),
    ('SKU-002', 9.99, 'USD');