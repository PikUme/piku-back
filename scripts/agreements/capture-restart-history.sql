-- Capture after the controlled signup and before restarting the server.
CREATE TEMPORARY TABLE agreement_restart_history AS
SELECT user_id, agreement_type, agreement_version, accepted_at
FROM user_agreements;
