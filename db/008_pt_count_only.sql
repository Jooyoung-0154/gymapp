-- 대상: PT 이용권의 횟수제 전환
-- PT 이용 가능 여부를 횟수로 관리하며 기존 날짜는 이력으로 보존합니다.
BEGIN;
ALTER TABLE gym.pt_passes
 ALTER COLUMN starts_on DROP NOT NULL,
 ALTER COLUMN original_expires_on DROP NOT NULL,
 ALTER COLUMN current_expires_on DROP NOT NULL;
COMMIT;
