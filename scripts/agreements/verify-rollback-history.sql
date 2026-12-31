-- Run in the same session after recovery. Zero rows is required.
SELECT h.user_id, 'changed_or_missing_rollback_history' AS violation
FROM agreement_rollback_history h
LEFT JOIN user_agreements a ON a.user_id = h.user_id AND BINARY a.user_id = BINARY h.user_id
  AND a.agreement_type = h.agreement_type AND BINARY a.agreement_type = BINARY h.agreement_type
  AND a.agreement_version = h.agreement_version AND BINARY a.agreement_version = BINARY h.agreement_version
WHERE NOT (a.accepted_at <=> h.accepted_at);
