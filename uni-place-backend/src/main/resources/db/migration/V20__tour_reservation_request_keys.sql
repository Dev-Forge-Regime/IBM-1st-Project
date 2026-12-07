CREATE TABLE tour_reservation_requests (
    idempotency_key CHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    tour_id INT NULL,
    PRIMARY KEY (idempotency_key),
    UNIQUE KEY uq_tour_request_booking (tour_id),
    CONSTRAINT fk_tour_request_booking FOREIGN KEY (tour_id)
        REFERENCES room_reservation(tour_id) ON DELETE CASCADE
) ENGINE=InnoDB;
