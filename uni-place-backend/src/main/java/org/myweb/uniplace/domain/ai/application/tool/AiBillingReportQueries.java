package org.myweb.uniplace.domain.ai.application.tool;

final class AiBillingReportQueries {
    // 1,000 of the database's 12-digit amounts still fit exactly in an Excel number.
    static final int MAX_ROWS = 1_000;

    static final String CHARGES = """
        SELECT b.building_nm, r.room_no, u.user_nm, mc.charge_id,
               mc.billing_dt, mc.charge_type, mc.price, mc.charge_st, mc.payment_id, c.payment_day
        FROM monthly_charge mc
        JOIN contract c ON c.contract_id = mc.contract_id
        JOIN rooms r ON r.room_id = c.room_id
        JOIN building b ON b.building_id = r.building_id
        JOIN users u ON u.user_id = c.user_id
        WHERE mc.billing_dt = ? AND (? IS NULL OR b.building_nm = ?)
        ORDER BY b.building_nm, r.room_no, mc.charge_id
        LIMIT %d
        """.formatted(MAX_ROWS + 1);

    // The delivery room identifies the original building. For older orders use the contract on the order date.
    static final String PAYMENTS = """
        SELECT b.building_nm, r.room_no, u.user_nm, p.payment_id, DATE(p.paid_at) AS paid_date,
               sg.service_goods_nm, p.total_price, p.captured_price, p.currency, p.provider
        FROM payment p
        JOIN users u ON u.user_id = p.user_id
        LEFT JOIN service_goods sg ON sg.service_goods_id = p.service_goods_id
        LEFT JOIN orders o ON o.order_id = p.target_id AND o.user_id = p.user_id
        LEFT JOIN room_service_order delivery ON delivery.order_id = (
            SELECT rs.order_id FROM room_service_order rs
            WHERE rs.parent_order_id = o.order_id AND rs.user_id = p.user_id
            ORDER BY rs.order_id LIMIT 1
        )
        LEFT JOIN contract c ON delivery.room_id IS NULL AND c.contract_id = (
            SELECT history.contract_id FROM contract history
            WHERE history.user_id = p.user_id AND history.contract_st IN ('active', 'ended')
              AND DATE(COALESCE(o.order_created_at, p.created_at, p.paid_at))
                  BETWEEN history.contract_start AND history.contract_end
            ORDER BY history.contract_start DESC, history.contract_id DESC LIMIT 1
        )
        LEFT JOIN rooms r ON r.room_id = COALESCE(delivery.room_id, c.room_id)
        LEFT JOIN building b ON b.building_id = r.building_id
        WHERE p.target_type = 'order' AND p.payment_st = 'paid' AND p.paid_at >= ? AND p.paid_at < ?
          AND (? IS NULL OR b.building_nm = ?)
        ORDER BY b.building_nm, r.room_no, p.paid_at, p.payment_id
        LIMIT %d
        """.formatted(MAX_ROWS + 1);

    private AiBillingReportQueries() {
    }
}
