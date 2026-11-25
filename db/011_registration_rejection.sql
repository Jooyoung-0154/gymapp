BEGIN;
ALTER TABLE gym.accounts DROP CONSTRAINT IF EXISTS accounts_status_check,
    ADD CONSTRAINT accounts_status_check CHECK (status IN ('PENDING','ACTIVE','SUSPENDED','WITHDRAWN','REJECTED'));
ALTER TABLE gym.members DROP CONSTRAINT IF EXISTS members_status_check,
    ADD CONSTRAINT members_status_check CHECK (status IN ('PENDING','ACTIVE','SUSPENDED','WITHDRAWN','REJECTED'));
COMMIT;
