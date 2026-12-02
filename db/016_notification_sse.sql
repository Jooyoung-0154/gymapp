-- 대상: 016_notification_sse.sql
-- 알림 저장·읽음 변경의 커밋 뒤에만 SSE 서버를 깨웁니다. 본문·세션 토큰은 전송하지 않습니다.
BEGIN;
CREATE OR REPLACE FUNCTION gym.notify_inbox_changed() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
 PERFORM pg_notify('gym_inbox_changed', NEW.recipient_account_id::text);
 RETURN NEW;
END;
$$;
DROP TRIGGER IF EXISTS notifications_sse_changed ON gym.notifications;
CREATE TRIGGER notifications_sse_changed AFTER INSERT OR UPDATE OF read_at ON gym.notifications
FOR EACH ROW EXECUTE FUNCTION gym.notify_inbox_changed();
COMMIT;
