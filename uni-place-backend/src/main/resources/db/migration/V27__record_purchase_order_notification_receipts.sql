CREATE TABLE ai_order_notification_receipt (
    action_id CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    owner_id VARCHAR(50) NOT NULL,
    request_id CHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    delivered_at DATETIME(6) NULL,
    PRIMARY KEY (action_id),
    UNIQUE KEY uq_order_notification_request (owner_id, request_id)
) ENGINE=InnoDB;
