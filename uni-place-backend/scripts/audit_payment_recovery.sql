-- MySQL 8.4, V26+. Review only. A pending record does not authorize a retry.
-- Never include gateway references, fingerprints, customer identifiers or payloads in this report.
WITH confirmed_items AS (
    SELECT r.payment_id, r.refund_id, i.order_item_id,
           p.target_type, p.target_id, o.order_id, o.order_quantity,
           SUM(i.quantity) OVER (PARTITION BY r.payment_id, i.order_item_id) AS refunded_quantity
    FROM payment_refund_item i
    JOIN payment_refund r ON r.refund_id = i.refund_id AND r.refund_st = 'done'
    JOIN payment p ON p.payment_id = r.payment_id
    LEFT JOIN order_items o ON o.order_item_id = i.order_item_id
), review AS (
    SELECT payment_id, NULL AS refund_id, NULL AS order_item_id,
           CASE
               WHEN payment_st = 'disputed' THEN 'PAYMENT_DISPUTED'
               WHEN approval_requested_at IS NOT NULL THEN 'APPROVAL_UNRESOLVED'
               WHEN payment_st = 'pending' THEN 'PENDING_WITHOUT_MARKER'
               ELSE 'READY_WITHOUT_MARKER'
           END AS issue
    FROM payment
    WHERE payment_st IN ('ready', 'pending', 'disputed')
    UNION ALL
    SELECT r.payment_id, r.refund_id, NULL,
           CASE
               WHEN p.payment_id IS NULL THEN 'REFUND_PAYMENT_MISSING'
               WHEN refund_st IS NULL THEN 'REFUND_STATUS_UNKNOWN'
               WHEN gateway_confirmed_at IS NOT NULL THEN 'REFUND_SETTLEMENT_PENDING'
               WHEN NULLIF(TRIM(request_fingerprint), '') IS NULL THEN 'REFUND_WITHOUT_MARKER'
               ELSE 'REFUND_UNRESOLVED'
           END
    FROM payment_refund r
    LEFT JOIN payment p ON p.payment_id = r.payment_id
    WHERE p.payment_id IS NULL OR r.refund_st = 'requested' OR r.refund_st IS NULL
    UNION ALL
    -- A partial import can leave orphan rows even if foreign key checks are now enabled.
    SELECT NULL, i.refund_id, i.order_item_id, 'REFUND_RECEIPT_MISSING'
    FROM payment_refund_item i
    LEFT JOIN payment_refund r ON r.refund_id = i.refund_id
    WHERE r.refund_id IS NULL
    UNION ALL
    SELECT payment_id, refund_id, order_item_id,
           CASE
               WHEN order_id IS NULL THEN 'REFUND_ITEM_MISSING'
               WHEN target_type <> 'order' OR target_id <> order_id THEN 'REFUND_ITEM_WRONG_ORDER'
               WHEN refunded_quantity > order_quantity THEN 'REFUND_ITEM_OVER_QUANTITY'
           END
    FROM confirmed_items
)
SELECT payment_id, refund_id, order_item_id, issue
FROM review
WHERE issue IS NOT NULL
ORDER BY payment_id, refund_id, order_item_id;
