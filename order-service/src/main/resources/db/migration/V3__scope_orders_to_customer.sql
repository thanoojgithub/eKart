ALTER TABLE orders
    ADD COLUMN customer_id VARCHAR(255);

UPDATE orders
SET customer_id = 'legacy:' || id::text
WHERE customer_id IS NULL;

ALTER TABLE orders
    ALTER COLUMN customer_id SET NOT NULL;

ALTER TABLE orders
    DROP CONSTRAINT orders_idempotency_key_key,
    ADD CONSTRAINT orders_customer_idempotency_key
        UNIQUE (customer_id, idempotency_key);
