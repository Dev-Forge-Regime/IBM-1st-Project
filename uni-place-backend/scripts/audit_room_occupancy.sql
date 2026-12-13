-- MySQL 8.4 / Flyway V26 or V27. Run after the daily KST transition on a read-only snapshot.
-- Rental dates include the final day. Maintenance and reserved states are preserved.
WITH rental_day AS (
    SELECT DATE(UTC_TIMESTAMP() + INTERVAL 9 HOUR) AS today_kst
), occupancy AS (
    SELECT r.room_id, r.room_st, d.today_kst, COUNT(c.contract_id) AS active_contracts
    FROM rooms r
    JOIN building b ON b.building_id = r.building_id AND b.delete_yn = 'N'
    CROSS JOIN rental_day d
    LEFT JOIN contract c ON c.room_id = r.room_id AND c.contract_st = 'active'
                          AND d.today_kst BETWEEN c.contract_start AND c.contract_end
    WHERE r.delete_yn = 'N'
    GROUP BY r.room_id, r.room_st, d.today_kst
)
SELECT * FROM occupancy
WHERE active_contracts > 1
   OR (room_st = 'available' AND active_contracts = 1)
   OR (room_st = 'contracted' AND active_contracts = 0)
ORDER BY room_id;
