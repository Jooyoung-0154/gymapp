-- 대상: 015_notifications_runtime.sql
-- 앱 내부 알림·수신 설정과 설정 동시 변경 버전을 준비합니다.
BEGIN;
INSERT INTO gym.notification_types(code,push_title,push_body) VALUES('JOURNAL','일지 알림','새 수업 일지가 있습니다') ON CONFLICT DO NOTHING;
INSERT INTO gym.notification_types(code,push_title,push_body) VALUES
('FACILITY_EXPIRY','이용권 알림','이용권 알림이 있습니다'),
('PT_EXPIRY','이용권 알림','이용권 알림이 있습니다'),
('PT_BOOKED','예약 알림','예약이 확정됐어요'),
('PT_CHANGED','예약 알림','예약이 변경됐어요'),
('PT_CANCELLED','예약 알림','예약이 취소됐어요'),
('PT_REMINDER','수업 알림','예정된 수업이 있어요'),
('REWARD','보상 알림','출석 보상이 있어요'),
('PAUSE_RESULT','휴회 알림','휴회 처리 결과가 있어요'),
('CHANGE_PROPOSAL','일정 알림','일정 변경 제안이 있어요'),
('CHANGE_RESPONSE','일정 알림','일정 변경 결과가 있어요'),
('TRAINER_CHANGED','담당 알림','담당 트레이너가 변경됐어요'),
('LESSON_UNRECORDED','수업 알림','수업 결과 확인이 필요해요') ON CONFLICT DO NOTHING;
CREATE TABLE IF NOT EXISTS gym.notification_preference_versions(account_id bigint PRIMARY KEY REFERENCES gym.accounts,version integer NOT NULL DEFAULT 0);
GRANT SELECT ON gym.notification_types TO gym_app;
GRANT SELECT,INSERT,UPDATE ON gym.notifications,gym.notification_preferences,gym.notification_preference_versions TO gym_app;
GRANT USAGE,SELECT ON SEQUENCE gym.notifications_id_seq TO gym_app;
COMMIT;
