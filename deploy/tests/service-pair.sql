-- Accounts and data for a disposable database after Flyway runs.
INSERT INTO users (user_id, user_nm, user_email, user_pwd, user_birth, user_tel, user_role, first_sign)
VALUES
  ('pair-tenant', 'Pair tenant', 'pair-tenant@example.invalid',
   '$2b$10$D13LblwPGo7BI.zjNDqZ5uvfOLWxRSKCA6pr97gZI0J1z7vAYNupW', '2000-01-01', '01000001991', 'tenant', 'N'),
  ('pair-admin', 'Pair admin', 'pair-admin@example.invalid',
   '$2b$10$D13LblwPGo7BI.zjNDqZ5uvfOLWxRSKCA6pr97gZI0J1z7vAYNupW', '2000-01-01', '01000001992', 'admin', 'N');

INSERT INTO payment (payment_id, user_id, service_goods_id, target_type, target_id, total_price,
                     captured_price, provider, merchant_uid, payment_st, paid_at)
VALUES (940001, 'pair-tenant', 1, 'order', 1, 10000, 10000, 'fixture', 'service-pair-payment', 'paid', '2026-12-01 00:00:00');
INSERT INTO payment_refund (payment_id, refund_price, refund_st) VALUES (940001, 5000, 'done');

INSERT INTO product (prod_id, prod_nm, prod_price, prod_stock, code, prod_desc)
SELECT 940001, 'Service pair stock fixture', 1000, 1, code, 'Synthetic'
FROM common_code ORDER BY code LIMIT 1;
INSERT INTO product_building_stock (prod_id, building_id, stock) VALUES (940001, 1, 1);
