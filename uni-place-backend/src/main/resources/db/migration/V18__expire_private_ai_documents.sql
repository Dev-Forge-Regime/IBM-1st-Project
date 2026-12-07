ALTER TABLE private_ai_document_files
    MODIFY content LONGBLOB NULL,
    ADD COLUMN expires_at DATETIME(6) NULL,
    ADD COLUMN purged_at DATETIME(6) NULL,
    ADD INDEX ix_private_ai_document_cleanup (purged_at, expires_at, file_id);
