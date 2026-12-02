ALTER TABLE products ADD COLUMN deleted BOOLEAN NOT NULL DEFAULT FALSE;
-- One jin is 500g; prices always use this base regardless of display weight preference.
ALTER TABLE products ADD COLUMN unit_price DECIMAL(12,2) CHECK (unit_price >= 0);
