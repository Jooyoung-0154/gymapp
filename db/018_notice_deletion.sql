-- 대상: 018_notice_deletion.sql
-- 공지사항 삭제를 기록하고 목록·본문·첨부의 접근을 함께 차단합니다.
BEGIN;
ALTER TABLE gym.posts ADD COLUMN IF NOT EXISTS deleted_at timestamptz;
COMMIT;
