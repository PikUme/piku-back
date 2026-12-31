-- Run after migration, before reopening signup. Keep the same MySQL session.
CREATE TEMPORARY TABLE agreement_migration_history AS
SELECT user_id, agreement_type, agreement_version, accepted_at
FROM user_agreements;
