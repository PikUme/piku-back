-- Counts before reopening signup. Preserved keys must equal captured rows.
SELECT COUNT(*) AS captured_rows,
  COUNT(a.user_id) AS preserved_keys,
  COALESCE(SUM(a.accepted_at <=> h.accepted_at), 0) AS preserved_timestamps,
  (SELECT COUNT(*) FROM user_agreements) AS current_rows
FROM agreement_migration_history h
LEFT JOIN user_agreements a ON a.user_id = h.user_id AND BINARY a.user_id = BINARY h.user_id
  AND a.agreement_type = h.agreement_type AND BINARY a.agreement_type = BINARY h.agreement_type
  AND a.agreement_version = h.agreement_version AND BINARY a.agreement_version = BINARY h.agreement_version;
