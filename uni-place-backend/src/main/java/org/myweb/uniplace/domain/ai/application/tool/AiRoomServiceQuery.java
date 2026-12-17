package org.myweb.uniplace.domain.ai.application.tool;

final class AiRoomServiceQuery {
    private AiRoomServiceQuery() {}

    // Count purchases only in the building that can fulfil a repeat order.
    // Multiple leases in one building must not multiply the purchased quantity.
    static final String AVAILABLE = """
        WITH eligible AS (
            SELECT DISTINCT r.building_id FROM contract c
            JOIN rooms r ON r.room_id = c.room_id AND r.delete_yn = 'N'
            WHERE c.user_id = ? AND c.contract_st = 'active' AND ? BETWEEN c.contract_start AND c.contract_end
        ), purchases AS (
            SELECT i.building_id, i.prod_id, SUM(GREATEST(0, i.order_quantity - COALESCE((
                SELECT SUM(ri.quantity) FROM payment_refund f
                JOIN payment_refund_item ri ON ri.refund_id = f.refund_id
                WHERE f.payment_id = o.payment_id AND f.refund_st = 'done' AND ri.order_item_id = i.order_item_id
            ), 0))) AS quantity
            FROM orders o
            JOIN order_items i ON i.order_id = o.order_id
            JOIN eligible e ON e.building_id = i.building_id
            WHERE o.user_id = ? AND o.order_st = 'paid'
            GROUP BY i.building_id, i.prod_id
        )
        SELECT p.prod_id, p.prod_nm, CAST(p.prod_price AS SIGNED) AS prod_price, b.building_id, b.building_nm,
               CAST(COALESCE(h.quantity, 0) AS SIGNED) AS my_quantity
        FROM eligible e
        JOIN building b ON b.building_id = e.building_id AND b.delete_yn = 'N'
        JOIN product_building_stock s ON s.building_id = e.building_id AND s.stock > 0
        JOIN product p ON p.prod_id = s.prod_id AND p.prod_st = 'on_sale' AND p.prod_price BETWEEN 1 AND 2147483647
        LEFT JOIN purchases h ON h.building_id = b.building_id AND h.prod_id = p.prod_id
        ORDER BY my_quantity DESC, p.prod_id, b.building_id
        LIMIT 10
        """;
}
