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

-- Two residents in the same building. The first one leaves early with a future booking.
INSERT INTO users (user_id, user_nm, user_email, user_pwd, user_birth, user_tel, user_role, first_sign)
SELECT 'pair-next', 'Next resident', 'pair-next@example.invalid', user_pwd, '2000-01-01', '01000001993', 'tenant', 'N'
FROM users WHERE user_id = 'pair-tenant';
INSERT INTO rooms (room_id, room_no, floor, room_size, building_id, rent_price, room_st)
VALUES (974001, 9741, 9, 32, 1, 100, 'contracted'), (974002, 9742, 9, 32, 1, 100, 'contracted');
INSERT INTO common_space (space_id, space_nm, building_id, space_capacity, space_floor)
VALUES (974003, 'Pair meeting room', 1, 4, 9);
SET @today_kst = DATE(UTC_TIMESTAMP() + INTERVAL 9 HOUR);
INSERT INTO contract (contract_id, user_id, room_id, contract_start, contract_end, rent_price, payment_day,
                      contract_st, lessor_nm, lessor_tel, lessor_addr, lessor_rrn)
VALUES
  (974001, 'pair-tenant', 974001, @today_kst - INTERVAL 30 DAY, @today_kst + INTERVAL 2 DAY,
   100, 1, 'active', 'Fixture', '000', 'Fixture', 'fixture'),
  (974002, 'pair-next', 974002, @today_kst - INTERVAL 30 DAY, @today_kst + INTERVAL 30 DAY,
   100, 1, 'active', 'Fixture', '000', 'Fixture', 'fixture');
