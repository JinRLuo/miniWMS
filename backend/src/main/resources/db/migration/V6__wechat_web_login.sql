CREATE TABLE wechat_web_logins (
    ticket CHAR(32) PRIMARY KEY,
    owner_key CHAR(64) NOT NULL,
    requester_key CHAR(64) NOT NULL,
    state VARCHAR(16) NOT NULL,
    user_id BIGINT,
    verification_code CHAR(6) NOT NULL,
    created_at BIGINT NOT NULL,
    expires_at BIGINT NOT NULL,
    FOREIGN KEY (user_id) REFERENCES users(id)
);
CREATE INDEX idx_wechat_web_logins_owner ON wechat_web_logins(owner_key, created_at);
CREATE INDEX idx_wechat_web_logins_requester ON wechat_web_logins(requester_key, created_at);
CREATE INDEX idx_wechat_web_logins_expiry ON wechat_web_logins(expires_at);
