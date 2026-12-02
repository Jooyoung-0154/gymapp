-- 대상: 020_pause_admin_deletion.sql
-- 처리된 휴회 신청을 관리자 목록에서만 삭제하고 한도·이용권·회원 이력을 보존합니다.
BEGIN;
ALTER TABLE gym.pause_requests ADD COLUMN IF NOT EXISTS admin_deleted_at timestamptz;
ALTER TABLE gym.pause_requests ADD COLUMN IF NOT EXISTS admin_deleted_by bigint REFERENCES gym.accounts(id);
COMMIT;
