-- Only new submissions are enqueued. Existing unclassified complaints may already have sent alerts.
CREATE TABLE complaint_notification_queue (
    comp_id INT PRIMARY KEY,
    next_attempt_at DATETIME(6) NOT NULL,
    attempt INT NOT NULL DEFAULT 0,
    KEY ix_complaint_notification_due (next_attempt_at, comp_id),
    CONSTRAINT fk_complaint_notification FOREIGN KEY (comp_id) REFERENCES complain(comp_id) ON DELETE CASCADE
) ENGINE=InnoDB;
