-- PT is managed by credits only. Historical dates remain for reference.
BEGIN;
ALTER TABLE gym.pt_passes
 ALTER COLUMN starts_on DROP NOT NULL,
 ALTER COLUMN original_expires_on DROP NOT NULL,
 ALTER COLUMN current_expires_on DROP NOT NULL;
COMMIT;
