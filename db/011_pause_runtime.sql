-- 대상: gym_app의 휴회 권한
-- 휴회 신청과 정책을 처리하고 시설 이용권 만료일 및 조정 이력을 저장할 권한을 부여합니다.
BEGIN;
GRANT SELECT,INSERT,UPDATE ON gym.pause_requests TO gym_app;
GRANT SELECT,INSERT ON gym.pause_policy_versions,gym.membership_adjustments TO gym_app;
GRANT UPDATE ON gym.memberships TO gym_app;
GRANT USAGE,SELECT ON SEQUENCE gym.pause_requests_id_seq,gym.pause_policy_versions_id_seq,gym.membership_adjustments_id_seq TO gym_app;
COMMIT;
