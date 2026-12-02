-- 대상: accounts_status_check, members_status_check
-- 가입 거절을 계정과 회원 양쪽에 기록할 수 있도록 REJECTED 상태를 허용합니다.
BEGIN;
ALTER TABLE gym.accounts DROP CONSTRAINT IF EXISTS accounts_status_check,
    ADD CONSTRAINT accounts_status_check CHECK (status IN ('PENDING','ACTIVE','SUSPENDED','WITHDRAWN','REJECTED'));
ALTER TABLE gym.members DROP CONSTRAINT IF EXISTS members_status_check,
    ADD CONSTRAINT members_status_check CHECK (status IN ('PENDING','ACTIVE','SUSPENDED','WITHDRAWN','REJECTED'));
COMMIT;
