ALTER TABLE payment_refund
    ADD COLUMN request_fingerprint CHAR(64) NULL,
    ADD COLUMN gateway_confirmed_at DATETIME NULL;
