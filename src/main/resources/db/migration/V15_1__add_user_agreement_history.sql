CREATE TABLE user_agreements (
  user_id varchar(36) NOT NULL,
  agreement_type varchar(16) NOT NULL,
  agreement_version varchar(32) NOT NULL,
  accepted_at datetime(6) NOT NULL,
  PRIMARY KEY (user_id, agreement_type, agreement_version),
  CONSTRAINT fk_user_agreements_user
    FOREIGN KEY (user_id) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT INTO user_agreements (user_id, agreement_type, agreement_version, accepted_at)
SELECT u.id, agreement_types.agreement_type, '2025-07-24', u.created_at
FROM users AS u
CROSS JOIN (
  SELECT 'TERMS' AS agreement_type
  UNION ALL
  SELECT 'PRIVACY'
) AS agreement_types
WHERE u.deleted_at IS NULL
  AND u.created_at IS NOT NULL;
