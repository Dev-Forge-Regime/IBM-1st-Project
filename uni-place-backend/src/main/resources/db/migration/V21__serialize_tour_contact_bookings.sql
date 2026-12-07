ALTER TABLE room_reservation
    ADD COLUMN tour_contact_normalized VARCHAR(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin
        GENERATED ALWAYS AS (REPLACE(REPLACE(tour_tel, '-', ''), ' ', '')) VIRTUAL,
    ADD INDEX ix_tour_contact_schedule (tour_contact_normalized, tour_start_at, tour_end_at, tour_st);

CREATE TABLE tour_contact_booking_locks (
    contact_key BINARY(32) NOT NULL,
    PRIMARY KEY (contact_key)
) ENGINE=InnoDB;
