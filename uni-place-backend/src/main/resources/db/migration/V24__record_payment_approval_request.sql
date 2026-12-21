ALTER TABLE payment
    ADD COLUMN approval_requested_at DATETIME NULL,
    ADD COLUMN approval_lookup_ref VARCHAR(100) NULL;
