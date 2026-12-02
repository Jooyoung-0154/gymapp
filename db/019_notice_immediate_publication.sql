-- 대상: 019_notice_immediate_publication.sql
-- 삭제되지 않은 기존 공지사항의 초안/게시 해제 상태를 없애 회원에게 동일하게 표시합니다.
BEGIN;
WITH recovered AS (
 UPDATE gym.posts SET status='PUBLISHED',published_at=COALESCE(published_at,now()),version=version+1,updated_at=now()
 WHERE type='NOTICE' AND deleted_at IS NULL AND status IN ('DRAFT','UNPUBLISHED')
 RETURNING *
), history AS (
 -- [정의] 원 소유 계정과 연결한 이력이며, 실제 처리 주체는 systemMigration과 SYSTEM 감사 기록으로 구분합니다.
 INSERT INTO gym.post_revisions(post_id,version,snapshot,editor_account_id)
 SELECT r.id,r.version,to_jsonb(r)||jsonb_build_object('systemMigration',true,'migrationReason','NOTICE_IMMEDIATE_PUBLICATION'),r.author_account_id
 FROM recovered r RETURNING post_id,version
), audited AS (
 INSERT INTO gym.audit_events(actor_type,target_type,target_id,action,reason_code,safe_metadata,purge_after)
 SELECT 'SYSTEM','POST',post_id::text,'NOTICE_PUBLISHED','REMOVE_NOTICE_DRAFT',jsonb_build_object('version',version,'migration','019_notice_immediate_publication'),now()+interval '90 days'
 FROM history RETURNING id
)
SELECT count(*) AS notices_published FROM audited;
COMMIT;
