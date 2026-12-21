ALTER TABLE inspection
    MODIFY COLUMN inspection_st ENUM('completed','issue_detected','no_change','analysis_failed',
        'analysis_pending','analysis_running','analysis_cancelled') NOT NULL DEFAULT 'completed',
    ADD COLUMN analysis_id CHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN analysis_started_at DATETIME(6) NULL COMMENT 'UTC',
    ADD INDEX ix_inspection_queue (inspection_st, analysis_started_at, inspection_id);

CREATE TABLE inspection_requests (
    inspector_id VARCHAR(50) NOT NULL,
    request_id CHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    inspection_id INT NULL,
    photo_hash BINARY(32) NULL,
    PRIMARY KEY (inspector_id, request_id),
    CONSTRAINT fk_inspection_request_parent FOREIGN KEY (inspection_id)
        REFERENCES inspection(inspection_id) ON DELETE SET NULL
) ENGINE=InnoDB;
