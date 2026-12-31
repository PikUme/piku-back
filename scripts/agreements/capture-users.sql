-- Keep this MySQL session open through migration and verification.
CREATE TEMPORARY TABLE agreement_migration_users AS
SELECT id, created_at, deleted_at FROM users;
