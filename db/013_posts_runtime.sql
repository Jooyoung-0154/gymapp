-- 대상: 013_posts_runtime.sql
-- 기존 게시물 테이블을 앱 계정에서 사용할 최소 권한을 부여합니다.
BEGIN;
GRANT SELECT,INSERT,UPDATE ON gym.posts TO gym_app;
GRANT SELECT,INSERT,DELETE ON gym.post_video_links TO gym_app;
GRANT SELECT,INSERT ON gym.post_revisions TO gym_app;
GRANT USAGE,SELECT ON SEQUENCE gym.posts_id_seq,gym.post_video_links_id_seq,gym.post_revisions_id_seq TO gym_app;
COMMIT;
