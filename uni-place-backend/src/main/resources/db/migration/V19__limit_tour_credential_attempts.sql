CREATE TABLE tour_credential_attempts (
    phone_key BINARY(32) NOT NULL,
    attempts INT NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    PRIMARY KEY (phone_key),
    KEY ix_tour_credential_attempts_expiry (expires_at)
) ENGINE=InnoDB;
