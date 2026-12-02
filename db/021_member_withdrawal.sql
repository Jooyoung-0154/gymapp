-- 대상: 021_member_withdrawal.sql
-- 웹 서버에 비공개 파기 대장 전체 권한을 주지 않고 본인 탈퇴 접수증만 생성합니다.
BEGIN;
CREATE OR REPLACE FUNCTION gym.enqueue_member_withdrawal(p_account_id bigint)
RETURNS TABLE(request_id bigint,requested_at timestamptz,target_complete_at timestamptz)
LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,pg_temp AS $$
BEGIN
 IF NOT EXISTS(SELECT 1 FROM gym.accounts a JOIN gym.members m ON m.account_id=a.id WHERE a.id=p_account_id AND a.status='WITHDRAWN' AND m.status='WITHDRAWN') THEN
  RAISE EXCEPTION 'Withdrawal access must be blocked before enqueueing';
 END IF;
 -- [처리 흐름] 앱은 전용 파기 역할을 얻지 않습니다. 미완료 접수만 생성하며 실제 파기 증거를 대신 기록하지 않습니다.
 UPDATE gym.push_devices SET revoked_at=now() WHERE account_id=p_account_id AND revoked_at IS NULL;
 RETURN QUERY INSERT INTO gym_private.deletion_requests(subject_ref,trigger_type,target_scope,status,target_complete_at)
 VALUES('account:'||p_account_id,'WITHDRAWAL','MEMBER_SERVICE_AND_BACKUPS','BLOCKED_ACCESS',now()+interval '24 hours')
 RETURNING gym_private.deletion_requests.id,gym_private.deletion_requests.requested_at,gym_private.deletion_requests.target_complete_at;
END;
$$;
REVOKE ALL ON FUNCTION gym.enqueue_member_withdrawal(bigint) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION gym.enqueue_member_withdrawal(bigint) TO gym_app;
COMMIT;
