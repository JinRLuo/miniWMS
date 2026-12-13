CREATE TABLE wechat_slot_codes (
    slot_id BIGINT NOT NULL,
    app_id VARBINARY(64) NOT NULL,
    code_url VARBINARY(512) NOT NULL,
    png BLOB NOT NULL,
    PRIMARY KEY (slot_id, app_id),
    UNIQUE (app_id, code_url),
    FOREIGN KEY (slot_id) REFERENCES shelf_slots(id)
);
