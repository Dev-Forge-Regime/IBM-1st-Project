-- MySQL 8.4 / Flyway V26 or V27. Run on a restored snapshot with a read-only account.
-- One finding per settled payment. Compare flagged IDs with provider records before any correction.
-- Pending/disputed payments and requested/failed refunds need separate provider review.
WITH charges AS (
    SELECT payment_id,
           SUM(CASE WHEN charge_st = 'paid' THEN price ELSE 0 END) AS paid_charges,
           SUM(charge_st <> 'paid') AS unpaid_links
    FROM monthly_charge
    WHERE payment_id IS NOT NULL
    GROUP BY payment_id
), refunds AS (
    SELECT payment_id,
           CASE WHEN COUNT(refund_price) = COUNT(*) THEN SUM(refund_price) END AS refunded
    FROM payment_refund
    WHERE refund_st = 'done'
    GROUP BY payment_id
), audit AS (
    SELECT p.payment_id, p.payment_st, p.currency, p.captured_price, r.refunded, c.paid_charges,
           CASE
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
           END AS issue
    FROM payment p
    LEFT JOIN charges c ON c.payment_id = p.payment_id
    LEFT JOIN refunds r ON r.payment_id = p.payment_id
    WHERE p.payment_st IN ('paid', 'cancelled')
)
SELECT * FROM audit WHERE issue IS NOT NULL ORDER BY payment_id;
