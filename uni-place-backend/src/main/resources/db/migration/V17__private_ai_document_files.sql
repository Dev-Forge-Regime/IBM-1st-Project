CREATE TABLE private_ai_document_files (
    file_id       INT NOT NULL PRIMARY KEY,
    owner_user_id VARCHAR(50) NULL,
    content       LONGBLOB NOT NULL,
    CONSTRAINT fk_private_ai_document_file FOREIGN KEY (file_id)
        REFERENCES files(file_id) ON DELETE CASCADE
) ENGINE=InnoDB;
