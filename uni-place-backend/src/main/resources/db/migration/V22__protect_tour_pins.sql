ALTER TABLE room_reservation
    MODIFY COLUMN tour_pwd VARCHAR(4) NULL,
    ADD COLUMN tour_pin_token VARCHAR(81) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD INDEX ix_tour_pin_token (tour_pin_token);
