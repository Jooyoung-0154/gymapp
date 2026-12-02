-- 대상: 006_streak_runtime.sql
-- 기존 보상 테이블·중복 제약을 재사용한다. 삭제 권한은 부여하지 않는다.
BEGIN;
GRANT SELECT ON gym.current_streak_evaluations TO gym_app;
GRANT SELECT,INSERT,UPDATE ON gym.streak_states TO gym_app;
GRANT SELECT,INSERT ON gym.streak_evaluations,gym.reward_awards,gym.membership_adjustments TO gym_app;
GRANT UPDATE(starts_on,current_expires_on,version) ON gym.memberships TO gym_app;
GRANT USAGE,SELECT ON SEQUENCE gym.streak_evaluations_id_seq,gym.reward_awards_id_seq,gym.membership_adjustments_id_seq TO gym_app;
COMMIT;
