-- Read-only review before enabling automatic rent reminders.
-- A room may have changed since signing. Confirm the original terms before taking action.
SELECT c.contract_id,
       c.contract_st,
       c.rent_type AS contract_rent_type,
       r.rent_type AS current_room_rent_type
FROM contract c
JOIN rooms r ON r.room_id = c.room_id
WHERE CAST(c.rent_type AS CHAR) <> CAST(r.rent_type AS CHAR)
ORDER BY c.contract_st IN ('active', 'approved') DESC, c.contract_id DESC;
