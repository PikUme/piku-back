-- Run before reopening signup and again after recovery. Zero rows is required.
SELECT h.user_id, 'changed_or_missing_history' AS violation
FROM agreement_migration_history h
LEFT JOIN user_agreements a ON a.user_id = h.user_id AND BINARY a.user_id = BINARY h.user_id
  AND a.agreement_type = h.agreement_type AND BINARY a.agreement_type = BINARY h.agreement_type
  AND a.agreement_version = h.agreement_version AND BINARY a.agreement_version = BINARY h.agreement_version
WHERE NOT (a.accepted_at <=> h.accepted_at)
UNION ALL
SELECT u.id, 'missing_or_inconsistent_required_pair'
FROM users u
LEFT JOIN user_agreements t ON t.user_id = u.id AND BINARY t.user_id = BINARY u.id
  AND t.agreement_type = 'TERMS' AND BINARY t.agreement_type = BINARY 'TERMS' AND t.agreement_version = '2025-07-24' AND BINARY t.agreement_version = BINARY '2025-07-24'
LEFT JOIN user_agreements p ON p.user_id = u.id AND BINARY p.user_id = BINARY u.id
  AND p.agreement_type = 'PRIVACY' AND BINARY p.agreement_type = BINARY 'PRIVACY' AND p.agreement_version = '2025-07-24' AND BINARY p.agreement_version = BINARY '2025-07-24'
WHERE u.deleted_at IS NULL
  AND (u.created_at IS NOT NULL OR NOT EXISTS (
    SELECT 1 FROM agreement_migration_users initial_user
    WHERE initial_user.id = u.id AND initial_user.created_at IS NULL
  ))
  AND (t.accepted_at IS NULL OR p.accepted_at IS NULL OR NOT (t.accepted_at <=> p.accepted_at));
