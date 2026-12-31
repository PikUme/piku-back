-- Existing refresh tokens cannot be converted to one-time Redis sessions.
DROP TABLE refresh_tokens;

ALTER TABLE fcm MODIFY COLUMN device_id varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT NULL;

ALTER TABLE fcm ADD COLUMN registration_id varchar(36) NULL;
UPDATE fcm SET registration_id = UUID() WHERE registration_id IS NULL;
ALTER TABLE fcm MODIFY COLUMN registration_id varchar(36) NOT NULL, ADD UNIQUE KEY uk_fcm_registration_id (registration_id);
