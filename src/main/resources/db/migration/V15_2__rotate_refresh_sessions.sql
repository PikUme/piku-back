-- Existing refresh tokens cannot be safely converted to one-time sessions.
DROP TABLE refresh_tokens;

CREATE TABLE refresh_sessions (
  id varchar(36) NOT NULL,
  user_id varchar(36) NOT NULL,
  device_id varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
  expires_at bigint NOT NULL,
  revoked boolean NOT NULL DEFAULT false,
  PRIMARY KEY (id),
  KEY idx_refresh_sessions_device (user_id, device_id),
  KEY idx_refresh_sessions_expiry (expires_at),
  CONSTRAINT fk_refresh_sessions_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE refresh_session_tokens (
  token_hash char(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  session_id varchar(36) NOT NULL,
  used boolean NOT NULL DEFAULT false,
  PRIMARY KEY (token_hash),
  KEY idx_refresh_session_tokens_session (session_id),
  CONSTRAINT fk_refresh_session_tokens_session FOREIGN KEY (session_id) REFERENCES refresh_sessions (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Push registration and refresh sessions use the same case-sensitive device IDs.
ALTER TABLE fcm MODIFY COLUMN device_id varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT NULL;
