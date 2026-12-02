-- 대상: gym.pt_journals, gym.pt_journal_revisions
-- 앱 계정에 수업 일지 조회·생성·수정과 변경 이력 추가에 필요한 권한을 부여합니다.
BEGIN;
GRANT SELECT,INSERT,UPDATE ON gym.pt_journals TO gym_app;
GRANT SELECT,INSERT ON gym.pt_journal_revisions TO gym_app;
GRANT USAGE,SELECT ON SEQUENCE gym.pt_journals_id_seq,gym.pt_journal_revisions_id_seq TO gym_app;
COMMIT;
