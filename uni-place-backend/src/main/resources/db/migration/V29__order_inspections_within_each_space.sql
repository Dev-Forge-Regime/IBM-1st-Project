-- Existing records (including failed attempts without a previous photo) keep their original pair.
ALTER TABLE inspection
    ADD COLUMN baseline_fixed BOOLEAN NOT NULL DEFAULT TRUE,
    ADD INDEX ix_inspection_space_queue (space_type, space_id, inspection_st, inspection_id);
