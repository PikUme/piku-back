-- Run after blocking and draining writes, before attempting rollback.
CREATE TEMPORARY TABLE agreement_rollback_history AS
SELECT user_id, agreement_type, agreement_version, accepted_at
FROM user_agreements;
