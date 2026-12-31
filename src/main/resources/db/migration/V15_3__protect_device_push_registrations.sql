ALTER TABLE fcm MODIFY COLUMN device_id varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin DEFAULT NULL;

CREATE INDEX idx_fcm_user_device ON fcm (user_id, device_id, id);
