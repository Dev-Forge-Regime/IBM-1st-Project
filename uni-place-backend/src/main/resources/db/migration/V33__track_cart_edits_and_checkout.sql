-- Older carts start at revision zero. Editing the contents releases the checkout reference.
ALTER TABLE cart
    ADD COLUMN edit_revision BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN checkout_order_id INT NULL;
