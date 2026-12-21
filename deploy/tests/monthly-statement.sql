-- Extend service-pair.sql only for the monthly workbook check.
INSERT INTO payment (payment_id, user_id, service_goods_id, target_type, target_id, currency,
                     total_price, captured_price, provider, merchant_uid, payment_st, paid_at)
VALUES
  (940002, 'pair-tenant', 1, 'monthly_charge', 2, 'KRW', 6000, 6000, 'fixture', 'statement-full', 'cancelled', '2026-12-31 23:59:59'),
  (940003, 'pair-admin', 1, 'order', 3, 'KRW', 5000, 5000, 'fixture', 'statement-other', 'paid', '2026-12-01 00:00:00'),
  (940004, 'pair-tenant', 1, 'order', 4, 'KRW', 2000, 2000, 'fixture', 'statement-next', 'paid', '2027-01-01 00:00:00'),
  (940005, 'pair-tenant', 1, 'monthly_charge', 5, 'USD', 20, 20, 'fixture', 'statement-unknown', 'disputed', '2026-12-31 12:00:00');

INSERT INTO payment_refund (payment_id, refund_price, refund_st) VALUES (940002, 6000, 'done');

-- A different month exercises the row limit and the exact-limit filtered export.
INSERT INTO payment (payment_id, user_id, service_goods_id, target_type, target_id,
                     total_price, captured_price, provider, merchant_uid, payment_st, paid_at)
WITH RECURSIVE sequence_numbers(n) AS (
    SELECT 1 UNION ALL SELECT n + 1 FROM sequence_numbers WHERE n < 1000
)
SELECT 950000 + n + offset_id, 'pair-tenant', 1, 'order', n + offset_id,
       10, 10, 'fixture', CONCAT('statement-bulk-', n + offset_id), 'paid', '2026-11-30 23:59:59'
FROM sequence_numbers CROSS JOIN (SELECT 0 AS offset_id UNION ALL SELECT 1000) offsets;
INSERT INTO payment (payment_id, user_id, service_goods_id, target_type, target_id,
                     total_price, captured_price, provider, merchant_uid, payment_st, paid_at)
VALUES (952001, 'pair-tenant', 1, 'monthly_charge', 2001, 10, 10, 'fixture', 'statement-limit', 'paid', '2026-11-30 23:59:59');

-- Future leases for the administrator workbook, isolated from the move-out fixtures.
INSERT INTO contract (contract_id, user_id, room_id, contract_start, contract_end, rent_price, payment_day,
                      rent_type, contract_st, lessor_nm, lessor_tel, lessor_addr, lessor_rrn)
VALUES
  (974004, 'pair-tenant', 974001, '2040-02-15', '2040-03-31', 70000, 31,
   'monthly_rent', 'approved', 'Fixture', '000', 'Fixture', 'fixture'),
  (974005, 'pair-next', 974002, '2040-02-15', '2040-03-31', 71000, 31,
   'monthly_rent', 'approved', 'Fixture', '000', 'Fixture', 'fixture');
INSERT INTO payment (payment_id, user_id, service_goods_id, target_type, target_id,
                     total_price, captured_price, provider, merchant_uid, payment_st, created_at)
VALUES (952002, 'pair-next', 2, 'monthly_charge', 974005, 71000, 0, 'fixture', 'statement-ready', 'ready', '2040-02-20');
INSERT INTO monthly_charge (charge_id, contract_id, charge_type, billing_dt, price, charge_st, payment_id)
VALUES (974005, 974005, ' MONTHLY_RENT ', '2040-02', 71000, 'unpaid', 952002);
