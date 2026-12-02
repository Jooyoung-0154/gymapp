-- 대상: 023_admin_deletion_status.sql
-- 운영자에게 탈퇴/파기 상태만 투영합니다. 비공개 원문·키·직접 테이블 권한은 제공하지 않습니다.
BEGIN;
CREATE OR REPLACE FUNCTION gym.admin_deletion_status(p_operator bigint,p_before bigint DEFAULT 9223372036854775807,p_open_only boolean DEFAULT true,p_request bigint DEFAULT NULL)
RETURNS jsonb LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,pg_temp AS $$
DECLARE result jsonb;
BEGIN
 IF NOT EXISTS(SELECT 1 FROM gym.accounts a JOIN gym.account_roles r ON r.account_id=a.id WHERE a.id=p_operator AND a.status='ACTIVE' AND r.role='OPERATOR') THEN RAISE EXCEPTION 'Active operator required'; END IF;
 WITH evidence AS (
  SELECT r.id,r.status,r.requested_at,r.target_complete_at,r.completed_at,r.exception_reason_code,r.responsible_ref,
   e.service_deleted_at,e.attempts,e.last_error_code,rv.mode review_mode,rr.status retention_status,rr.retain_until,
   proof.resources,proof.live_done,proof.backup_done,proof.key_done,
   lc.verified_at local_verified_at,CASE WHEN lc.request_id IS NOT NULL THEN 'LOCAL_PRACTICE_NO_BACKUPS' ELSE '' END completion_scope,
   COALESCE(lc.valid AND ls.active AND ls.valid AND ls.source_database=current_database() AND ls.external_none_declared_at IS NOT NULL
    AND e.service_deleted_at IS NOT NULL AND lc.verified_at>=e.service_deleted_at AND source_account.status='WITHDRAWN' AND source_account.password_hash IS NULL
    AND e.last_error_code IS NULL
    AND NOT EXISTS(SELECT 1 FROM gym.members WHERE account_id=source_account.id)
    AND NOT EXISTS(SELECT 1 FROM gym.account_sessions WHERE account_id=source_account.id)
    AND NOT EXISTS(SELECT 1 FROM gym.push_devices WHERE account_id=source_account.id)
    AND NOT EXISTS(SELECT 1 FROM gym.auth_codes WHERE account_id=source_account.id)
    AND NOT EXISTS(SELECT 1 FROM gym.mfa_enrollments WHERE account_id=source_account.id)
    AND NOT EXISTS(SELECT 1 FROM gym.account_roles WHERE account_id=source_account.id)
    AND lc.profile_fingerprint=encode(sha256(convert_to(encode(source_account.display_name_ciphertext,'hex')||':'||encode(source_account.phone_ciphertext,'hex')||':'||encode(source_account.phone_lookup_hmac,'hex'),'UTF8')),'hex')
    AND ((lc.retention_key_state='NONE' AND e.retained_record_id IS NULL) OR (lc.retention_key_state='RETAINED_VALID' AND rr.status='RETAINED' AND rr.retain_until>now()) OR (lc.retention_key_state='EXPIRED_REMOVED' AND rr.status='DESTROYED' AND rr.payload_ciphertext IS NULL AND rr.key_ref IS NULL)),false) local_verified
  FROM gym_private.deletion_requests r
  LEFT JOIN gym_private.member_purge_evidence e ON e.request_id=r.id
  LEFT JOIN gym_private.member_purge_reviews rv ON rv.request_id=r.id
  LEFT JOIN gym_private.retained_records rr ON rr.id=e.retained_record_id
  LEFT JOIN gym_private.local_privacy_completion lc ON lc.request_id=r.id
  LEFT JOIN gym_private.local_backup_scopes ls ON ls.id=lc.scope_id
  LEFT JOIN gym.accounts source_account ON r.subject_ref='account:'||source_account.id
  LEFT JOIN LATERAL (SELECT count(*) resources,
   bool_and(live_deleted_at IS NOT NULL) live_done,
   bool_and(backup_purged_at IS NOT NULL AND backup_purged_at>=live_deleted_at) backup_done,
   bool_and(kms_key_ref IS NULL OR (key_destroyed_at IS NOT NULL AND key_destroyed_at>=access_blocked_at)) key_done
   FROM gym_private.deletion_manifest WHERE request_id=r.id) proof ON true
  WHERE r.trigger_type='WITHDRAWAL' AND r.target_scope='MEMBER_SERVICE_AND_BACKUPS'
 ), classified AS (
  SELECT *,CASE
   WHEN status='COMPLETED' AND exception_reason_code IS NULL AND completed_at IS NOT NULL AND service_deleted_at IS NOT NULL AND resources>0 AND live_done AND ((completion_scope='' AND backup_done AND key_done) OR local_verified) THEN 'COMPLETED'
   WHEN status='COMPLETED' THEN 'VERIFY_REQUIRED'
   WHEN service_deleted_at IS NOT NULL THEN 'LIVE_PURGED'
   WHEN exception_reason_code='SETTLEMENT_REQUIRED' THEN 'SETTLEMENT'
   WHEN exception_reason_code='LIVE_PURGE_FAILED' THEN 'FAILED'
   WHEN status='EXCEPTION' THEN 'REVIEW'
   WHEN status='PURGING' THEN 'PURGING'
   ELSE 'RECEIVED' END stage
  FROM evidence
 ), page AS (
  SELECT * FROM classified WHERE (p_request IS NOT NULL OR id<p_before) AND (NOT p_open_only OR stage<>'COMPLETED') AND (p_request IS NULL OR id=p_request) ORDER BY id DESC LIMIT 21
 ), shown AS (
  SELECT * FROM page ORDER BY id DESC LIMIT 20
 ) SELECT jsonb_build_object(
  'summary',(SELECT jsonb_build_object('total',count(*),'pending',count(*) FILTER(WHERE stage<>'COMPLETED'),'completed',count(*) FILTER(WHERE stage='COMPLETED')) FROM classified),
  'nextCursor',CASE WHEN (SELECT count(*) FROM page)>20 THEN (SELECT min(id)::text FROM shown) ELSE '' END,
  'items',COALESCE((SELECT jsonb_agg(jsonb_build_object(
   'id',s.id::text,'stage',s.stage,'completionScope',s.completion_scope,'localVerifiedAt',s.local_verified_at,'requestedAt',s.requested_at,'targetCompleteAt',s.target_complete_at,
   'completedAt',CASE WHEN s.stage='COMPLETED' THEN s.completed_at END,'serviceDeletedAt',s.service_deleted_at,
   'overdue',s.stage<>'COMPLETED' AND s.target_complete_at<now(),'attempts',COALESCE(s.attempts,0),
   'reason',CASE WHEN s.exception_reason_code IN ('SETTLEMENT_REQUIRED','RETENTION_REVIEW_REQUIRED','RETENTION_RULE_UNAVAILABLE','STAFF_HISTORY_REVIEW_REQUIRED','SCHEMA_REVIEW_REQUIRED','ACCESS_NOT_BLOCKED','LIVE_PURGE_FAILED','BACKUP_AND_KEY_EVIDENCE_REQUIRED') THEN s.exception_reason_code ELSE '' END,
   'responsible',CASE s.responsible_ref WHEN 'privacy-desk' THEN 'DESK' WHEN 'privacy-worker' THEN 'WORKER' WHEN 'privacy-backup-operator' THEN 'BACKUP' WHEN 'privacy-local-verifier' THEN 'LOCAL' ELSE 'ADMIN' END,
   'retention',jsonb_build_object('mode',COALESCE(s.review_mode,''),'status',COALESCE(s.retention_status,''),'until',s.retain_until),
   'resources',COALESCE((SELECT jsonb_agg(jsonb_build_object('kind',kind,'liveDone',live_ok,'backupDone',backup_ok OR s.local_verified) ORDER BY kind) FROM (
    SELECT CASE
     WHEN resource_type IN ('visits','visit_revisions','occupancy_windows','streak_states','streak_evaluations','reward_awards','reward_reviews') THEN 'ATTENDANCE'
     WHEN resource_type IN ('pt_journals','pt_journal_revisions','content_incidents') THEN 'JOURNALS'
     WHEN resource_type IN ('memberships','membership_adjustments','pt_passes','pt_pass_adjustments','pt_bookings','pt_booking_changes','pt_booking_events','pt_credit_entries','pt_charge_exceptions','pt_holds','trainer_assignments','pause_requests') THEN 'CONTRACTS'
     WHEN resource_type IN ('ACCOUNT_PROFILE','AUDIT_MINIMIZED','members') THEN 'PROFILE'
     ELSE 'AUTH_AND_NOTIFICATIONS' END kind,
     bool_and(live_deleted_at IS NOT NULL) live_ok,bool_and(backup_purged_at IS NOT NULL) backup_ok
    FROM gym_private.deletion_manifest WHERE request_id=s.id GROUP BY 1
   ) grouped),'[]')
  ) ORDER BY s.id DESC) FROM shown s),'[]')
 ) INTO result;
 RETURN result;
END $$;
ALTER FUNCTION gym.admin_deletion_status(bigint,bigint,boolean,bigint) OWNER TO gym_privacy_executor;
REVOKE ALL ON FUNCTION gym.admin_deletion_status(bigint,bigint,boolean,bigint) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION gym.admin_deletion_status(bigint,bigint,boolean,bigint) TO gym_app;
COMMIT;
