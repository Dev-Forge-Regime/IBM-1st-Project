-- MySQL 8.4 / Flyway V26 or V27. Run on a restored snapshot with a read-only account.
-- One finding per settled payment. Compare flagged IDs with provider records before any correction.
-- Pending/disputed payments and requested/failed refunds need separate provider review.
WITH monthly AS (
    -- PaymentTargets accepts MCB:ids, MCB:provider:ids and MCB:provider~previousPayment:ids.
    SELECT payment_id, user_id,
           CASE WHEN REGEXP_LIKE(idempotency_key, '^MCB:', 'c')
                THEN REGEXP_REPLACE(idempotency_key, '^MCB:([^:]*:)?', '')
                ELSE CAST(target_id AS CHAR) END AS expected_ids
    FROM payment
    WHERE payment_st = 'paid' AND target_type = 'monthly_charge'
), charges AS (
    SELECT c.payment_id,
           SUM(CASE WHEN c.charge_st = 'paid' THEN c.price ELSE 0 END) AS paid_charges,
           SUM(c.charge_st <> 'paid') AS unpaid_links,
           JSON_ARRAYAGG(c.charge_id) AS actual_ids,
           MAX(NOT (CAST(k.user_id AS BINARY) <=> CAST(m.user_id AS BINARY))) AS wrong_owner
    FROM monthly_charge c
    LEFT JOIN contract k ON k.contract_id = c.contract_id
    LEFT JOIN monthly m ON m.payment_id = c.payment_id
    WHERE c.payment_id IS NOT NULL
    GROUP BY c.payment_id
), refunds AS (
    SELECT payment_id,
           MIN(refund_price) AS smallest_refund,
           CASE WHEN COUNT(refund_price) = COUNT(*) AND MIN(refund_price) > 0
                THEN SUM(refund_price) END AS refunded
    FROM payment_refund
    WHERE refund_st = 'done'
    GROUP BY payment_id
), audit AS (
    SELECT p.payment_id, p.payment_st, p.currency, p.captured_price, r.refunded, c.paid_charges,
           CASE
               WHEN r.smallest_refund <= 0 THEN 'INVALID_REFUND_AMOUNT'
               WHEN r.payment_id IS NOT NULL AND r.refunded IS NULL THEN 'UNKNOWN_REFUND'
               WHEN r.refunded > p.captured_price THEN 'OVER_REFUND'
               WHEN p.payment_st = 'cancelled' AND p.captured_price > 0
                    AND (r.refunded IS NULL OR r.refunded < p.captured_price) THEN 'CANCELLED_REFUND_GAP'
               WHEN p.payment_st = 'paid' AND r.refunded = p.captured_price THEN 'FULLY_REFUNDED_STILL_PAID'
               WHEN p.payment_st = 'cancelled' AND c.payment_id IS NOT NULL THEN 'CANCELLED_STILL_LINKED'
               -- A partial refund leaves the original paid charges linked until the final refund.
               WHEN p.payment_st = 'paid' AND p.target_type = 'monthly_charge'
                    AND (c.payment_id IS NULL OR c.unpaid_links > 0 OR c.paid_charges <> p.captured_price)
                    THEN 'CHARGE_MISMATCH'
               WHEN p.payment_st = 'paid' AND p.total_price <> p.captured_price THEN 'CAPTURE_MISMATCH'
               WHEN p.payment_st = 'paid' AND p.target_type = 'order' AND c.payment_id IS NOT NULL
                    THEN 'CHARGE_TARGET_MISMATCH'
               WHEN m.payment_id IS NOT NULL AND c.wrong_owner THEN 'CHARGE_OWNER_MISMATCH'
               -- Check syntax before interpreting the stored list as a JSON array of numeric IDs.
               WHEN m.payment_id IS NOT NULL
                    AND NOT REGEXP_LIKE(m.expected_ids, '^ *[1-9][0-9]{0,9} *(, *[1-9][0-9]{0,9} *)*$')
                    THEN 'UNKNOWN_CHARGE_IDS'
               -- Membership in both directions catches missing, extra and equally priced swapped charges.
               WHEN m.payment_id IS NOT NULL AND (
                       NOT JSON_CONTAINS(c.actual_ids, CAST(p.target_id AS JSON))
                    OR NOT JSON_CONTAINS(c.actual_ids, CONCAT('[', m.expected_ids, ']'))
                    OR NOT JSON_CONTAINS(CONCAT('[', m.expected_ids, ']'), c.actual_ids))
                    THEN 'CHARGE_ID_MISMATCH'
           END AS issue
    FROM payment p
    LEFT JOIN monthly m ON m.payment_id = p.payment_id
    LEFT JOIN charges c ON c.payment_id = p.payment_id
    LEFT JOIN refunds r ON r.payment_id = p.payment_id
    WHERE p.payment_st IN ('paid', 'cancelled')
)
SELECT * FROM audit WHERE issue IS NOT NULL ORDER BY payment_id;
