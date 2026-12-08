CREATE TABLE payment_refund_item (
    refund_id INT NOT NULL,
    order_item_id INT NOT NULL,
    quantity INT NOT NULL,
    PRIMARY KEY (refund_id, order_item_id),
    CONSTRAINT fk_payment_refund_item_refund FOREIGN KEY (refund_id) REFERENCES payment_refund(refund_id),
    CONSTRAINT chk_payment_refund_item_quantity CHECK (quantity > 0)
) ENGINE=InnoDB;
