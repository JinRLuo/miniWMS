CREATE TABLE app_branding (
    id INT PRIMARY KEY,
    name VARCHAR(32) NOT NULL,
    logo_version CHAR(36),
    logo_png MEDIUMBLOB,
    CHECK (id = 1)
);

INSERT INTO app_branding (id, name) VALUES (1, '小满库存助手');
