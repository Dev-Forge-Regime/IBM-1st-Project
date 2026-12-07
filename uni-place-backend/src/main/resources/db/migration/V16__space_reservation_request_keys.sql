CREATE TABLE space_reservation_requests (
    user_id VARCHAR(50) NOT NULL,
    idempotency_key CHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    reservation_id INT NULL,
    PRIMARY KEY (user_id, idempotency_key),
    UNIQUE KEY uq_space_request_booking (reservation_id),
    CONSTRAINT fk_space_request_user FOREIGN KEY (user_id) REFERENCES users(user_id) ON DELETE CASCADE,
    CONSTRAINT fk_space_request_booking FOREIGN KEY (reservation_id)
        REFERENCES space_reservations(reservation_id) ON DELETE CASCADE
) ENGINE=InnoDB;
