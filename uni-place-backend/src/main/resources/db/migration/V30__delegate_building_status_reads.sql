CREATE TABLE building_delegation (
    delegation_id INT AUTO_INCREMENT PRIMARY KEY,
    building_id INT NOT NULL,
    user_id VARCHAR(50) NOT NULL,
    scope ENUM('CONTRACT_READ', 'INSPECTION_READ') NOT NULL,
    granted_by VARCHAR(50) NOT NULL,
    request_id CHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    granted_at DATETIME(6) NOT NULL COMMENT 'UTC',
    expires_at DATETIME(6) NOT NULL COMMENT 'UTC, exclusive',
    revoked_at DATETIME(6) NULL COMMENT 'UTC',
    revoked_by VARCHAR(50) NULL,
    CONSTRAINT fk_delegate_building FOREIGN KEY (building_id) REFERENCES building(building_id),
    CONSTRAINT fk_delegate_user FOREIGN KEY (user_id) REFERENCES users(user_id),
    CONSTRAINT ck_delegate_expiry CHECK (expires_at > granted_at),
    CONSTRAINT ck_delegate_revoked CHECK ((revoked_at IS NULL) = (revoked_by IS NULL)),
    UNIQUE KEY uq_delegate_request (granted_by, request_id),
    KEY ix_delegate_access (user_id, building_id, scope, revoked_at, expires_at),
    KEY ix_delegate_history (building_id, delegation_id)
) ENGINE=InnoDB;

-- A room or common space can be reassigned. Require the original and current
-- building to match before exposing any record through a delegation.
ALTER TABLE contract
    ADD COLUMN access_building_id INT NULL,
    ADD KEY ix_contract_access (access_building_id, contract_id);
UPDATE contract c JOIN rooms r ON r.room_id = c.room_id
    SET c.access_building_id = r.building_id, c.updated_at = c.updated_at
    WHERE r.delete_yn = 'N';

ALTER TABLE inspection
    ADD COLUMN access_building_id INT NULL,
    ADD KEY ix_inspection_access (access_building_id, inspection_id);
UPDATE inspection i
    LEFT JOIN rooms r ON i.space_type = 'room' AND r.room_id = i.space_id AND r.delete_yn = 'N'
    LEFT JOIN common_space s ON i.space_type = 'common_space' AND s.space_id = i.space_id
    JOIN building b ON b.building_id = CASE i.space_type
        WHEN 'building' THEN i.space_id WHEN 'room' THEN r.building_id ELSE s.building_id END
    SET i.access_building_id = b.building_id, i.updated_at = i.updated_at
    WHERE b.delete_yn = 'N';
