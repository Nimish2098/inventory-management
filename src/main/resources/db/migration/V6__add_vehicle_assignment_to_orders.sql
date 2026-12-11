ALTER TABLE customer_order
    ADD COLUMN vehicle_id BIGINT;

ALTER TABLE customer_order
    ADD CONSTRAINT fk_customer_order_vehicle
        FOREIGN KEY (vehicle_id)
            REFERENCES vehicle(id);

CREATE INDEX idx_customer_order_vehicle_id
    ON customer_order(vehicle_id);