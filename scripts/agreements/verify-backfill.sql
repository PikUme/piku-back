-- Run only during the initial migration window, before signup resumes.
SELECT u.id AS user_id,
  CASE WHEN u.deleted_at IS NULL AND u.created_at IS NOT NULL
    THEN 'missing_or_changed_backfill' ELSE 'unexpected_backfill' END AS violation
FROM agreement_migration_users u
LEFT JOIN user_agreements t ON t.user_id = u.id AND BINARY t.user_id = BINARY u.id
  AND t.agreement_type = 'TERMS' AND BINARY t.agreement_type = BINARY 'TERMS' AND t.agreement_version = '2025-07-24' AND BINARY t.agreement_version = BINARY '2025-07-24'
LEFT JOIN user_agreements p ON p.user_id = u.id AND BINARY p.user_id = BINARY u.id
  AND p.agreement_type = 'PRIVACY' AND BINARY p.agreement_type = BINARY 'PRIVACY' AND p.agreement_version = '2025-07-24' AND BINARY p.agreement_version = BINARY '2025-07-24'
WHERE (u.deleted_at IS NULL AND u.created_at IS NOT NULL
       AND (NOT (t.accepted_at <=> u.created_at) OR NOT (p.accepted_at <=> u.created_at)))
   OR ((u.deleted_at IS NOT NULL OR u.created_at IS NULL)
       AND (t.user_id IS NOT NULL OR p.user_id IS NOT NULL));
