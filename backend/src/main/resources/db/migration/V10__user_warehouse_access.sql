CREATE TABLE user_warehouses (
    user_id BIGINT NOT NULL,
    warehouse_id BIGINT NOT NULL,
    PRIMARY KEY (user_id, warehouse_id),
    FOREIGN KEY (user_id) REFERENCES users(id),
    FOREIGN KEY (warehouse_id) REFERENCES warehouses(id)
);

-- Preserve the scope of accounts approved before warehouse-specific grants existed.
-- Future registrations receive no rows and therefore no warehouse access.
INSERT INTO user_warehouses(user_id, warehouse_id)
SELECT u.id, w.id FROM users u CROSS JOIN warehouses w WHERE u.approved=TRUE;
