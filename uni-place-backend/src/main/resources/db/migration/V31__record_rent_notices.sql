-- Retain delivery evidence when a tenant clears their notification inbox.
CREATE TABLE rent_notice_receipt (
    charge_id INT NOT NULL,
    due_date DATE NOT NULL,
    code VARCHAR(20) NOT NULL,
    delivered_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (charge_id, due_date, code),
    CONSTRAINT fk_rent_notice_charge FOREIGN KEY (charge_id) REFERENCES monthly_charge(charge_id) ON DELETE CASCADE
) ENGINE=InnoDB;
