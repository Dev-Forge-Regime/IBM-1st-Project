-- Existing orders and older clients have no request key. MySQL allows multiple NULLs per user.
ALTER TABLE orders
    ADD COLUMN checkout_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN checkout_fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD UNIQUE KEY uq_orders_user_checkout (user_id, checkout_key);
