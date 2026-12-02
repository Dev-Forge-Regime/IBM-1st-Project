-- Fixed slots have a single possible end time for each start time.
-- Cancelled/ended rows get NULL, so they can be retained and the slot reused.
-- Preflight for existing databases: resolve duplicate active bookings before migrating.
-- SELECT space_id, sr_start_at, COUNT(*) FROM space_reservations
-- WHERE sr_st IN ('requested','confirmed') GROUP BY space_id, sr_start_at HAVING COUNT(*) > 1;
ALTER TABLE space_reservations
    ADD COLUMN active_slot_start DATETIME GENERATED ALWAYS AS (
        CASE WHEN sr_st IN ('requested', 'confirmed') THEN sr_start_at ELSE NULL END
    ) VIRTUAL,
    ADD UNIQUE KEY uq_space_active_slot (space_id, active_slot_start);
