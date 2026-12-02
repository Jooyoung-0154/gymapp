-- 대상: 014_post_images.sql
-- 검증된 첨부를 비공개 DB에 저장하고 연결 삭제 시 함께 제거합니다.
BEGIN;
CREATE TABLE IF NOT EXISTS gym.post_image_data(image_id bigint PRIMARY KEY REFERENCES gym.post_images(id) ON DELETE CASCADE,body bytea NOT NULL CHECK(octet_length(body) BETWEEN 1 AND 5242880));
GRANT SELECT,INSERT,DELETE ON gym.post_images,gym.post_image_data TO gym_app;
GRANT USAGE,SELECT ON SEQUENCE gym.post_images_id_seq TO gym_app;
COMMIT;
