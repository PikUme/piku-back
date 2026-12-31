-- JDBC-owned refresh session tables for embedded test databases.
CREATE TABLE IF NOT EXISTS refresh_sessions (
    id varchar(36) PRIMARY KEY,
    user_id varchar(36) NOT NULL,
    device_id varchar(255) NOT NULL,
    expires_at bigint NOT NULL,
    revoked boolean NOT NULL DEFAULT false
);

CREATE INDEX IF NOT EXISTS idx_refresh_sessions_device ON refresh_sessions(user_id, device_id);
CREATE INDEX IF NOT EXISTS idx_refresh_sessions_expiry ON refresh_sessions(expires_at);

CREATE TABLE IF NOT EXISTS refresh_session_tokens (
    token_hash char(64) PRIMARY KEY,
    session_id varchar(36) NOT NULL,
    used boolean NOT NULL DEFAULT false,
    FOREIGN KEY (session_id) REFERENCES refresh_sessions(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_refresh_session_tokens_session ON refresh_session_tokens(session_id);
