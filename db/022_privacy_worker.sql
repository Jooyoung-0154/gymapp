-- 대상: 022_privacy_worker.sql
-- 탈퇴한 회원의 원본 자료 파기·분리보존·처리 증거를 웹 서버와 분리합니다.
BEGIN;
DO $$ BEGIN
 IF NOT EXISTS(SELECT 1 FROM pg_roles WHERE rolname='gym_purger') THEN CREATE ROLE gym_purger NOLOGIN; END IF;
 IF NOT EXISTS(SELECT 1 FROM pg_roles WHERE rolname='gym_privacy_executor') THEN CREATE ROLE gym_privacy_executor NOLOGIN; END IF;
 IF NOT EXISTS(SELECT 1 FROM pg_roles WHERE rolname='gym_privacy_worker') THEN CREATE ROLE gym_privacy_worker NOLOGIN; END IF;
 IF pg_has_role('gym_privacy_worker','gym_purger','MEMBER') OR pg_has_role('gym_privacy_worker','gym_privacy_executor','MEMBER') THEN RAISE EXCEPTION 'Worker login must only execute the scoped functions'; END IF;
 IF pg_has_role('gym_app','gym_purger','MEMBER') OR pg_has_role('gym_app','gym_privacy_executor','MEMBER') THEN RAISE EXCEPTION 'Application must not have privacy execution privileges'; END IF;
END $$;
GRANT gym_purger TO gym_privacy_executor;
GRANT USAGE ON SCHEMA gym,gym_private TO gym_privacy_executor;
GRANT USAGE ON SCHEMA gym TO gym_privacy_worker;

CREATE TABLE IF NOT EXISTS gym_private.member_purge_reviews(
 request_id bigint PRIMARY KEY REFERENCES gym_private.deletion_requests,
 mode text NOT NULL CHECK(mode IN ('NONE','RETAIN')),
 rule_id bigint REFERENCES gym_private.retention_rules,
 retention_start timestamptz,
 review_reference text NOT NULL CHECK(length(trim(review_reference)) BETWEEN 1 AND 200),
 reviewer_ref text NOT NULL,
 reviewed_at timestamptz NOT NULL DEFAULT now(),
 CHECK((mode='NONE' AND rule_id IS NULL AND retention_start IS NULL) OR (mode='RETAIN' AND rule_id IS NOT NULL AND retention_start IS NOT NULL))
);
CREATE TABLE IF NOT EXISTS gym_private.member_purge_evidence(
 request_id bigint PRIMARY KEY REFERENCES gym_private.deletion_requests,
 service_deleted_at timestamptz,
 retained_record_id bigint REFERENCES gym_private.retained_records,
 row_counts jsonb NOT NULL DEFAULT '{}',
 attempts integer NOT NULL DEFAULT 0,
 last_error_code text,
 updated_at timestamptz NOT NULL DEFAULT now()
);
GRANT SELECT,INSERT,UPDATE ON gym_private.member_purge_reviews,gym_private.member_purge_evidence,gym_private.deletion_requests,gym_private.deletion_manifest,gym_private.retained_records TO gym_privacy_executor;
GRANT SELECT ON gym_private.retention_rules TO gym_privacy_executor;
-- [처리 흐름] FOR UPDATE/SHARE 잠금에 필요한 열 권한만 추가합니다. 보존 기간·활성 여부는 변경할 수 없습니다.
GRANT UPDATE(id) ON gym_private.retention_rules TO gym_privacy_executor;
GRANT UPDATE(id) ON gym.members TO gym_privacy_executor;
GRANT USAGE,SELECT ON SEQUENCE gym_private.deletion_requests_id_seq,gym_private.deletion_manifest_id_seq,gym_private.retained_records_id_seq TO gym_privacy_executor;

-- 대상: gym.review_member_purge()
-- [정의] 검토는 DB 관리 경로에만 허용해 작업자가 보존 근거를 스스로 승인하지 못하게 합니다.
CREATE OR REPLACE FUNCTION gym.review_member_purge(p_request bigint,p_operator bigint,p_mode text,p_reference text,p_rule bigint DEFAULT NULL,p_start timestamptz DEFAULT NULL)
RETURNS void LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,pg_temp AS $$
BEGIN
 IF NOT EXISTS(SELECT 1 FROM gym.accounts a JOIN gym.account_roles r ON r.account_id=a.id WHERE a.id=p_operator AND a.status='ACTIVE' AND r.role='OPERATOR') THEN RAISE EXCEPTION 'Active operator required'; END IF;
 PERFORM 1 FROM gym_private.deletion_requests WHERE id=p_request AND trigger_type='WITHDRAWAL' AND target_scope='MEMBER_SERVICE_AND_BACKUPS' AND status IN ('BLOCKED_ACCESS','EXCEPTION') FOR UPDATE;
 IF NOT FOUND OR EXISTS(SELECT 1 FROM gym_private.member_purge_evidence WHERE request_id=p_request AND service_deleted_at IS NOT NULL) THEN RAISE EXCEPTION 'Request is not reviewable'; END IF;
 IF p_mode='RETAIN' AND NOT EXISTS(SELECT 1 FROM gym_private.retention_rules WHERE id=p_rule AND enabled AND effective_from<=current_date AND record_category='MEMBER_CONTRACT' AND length(trim(legal_basis))>0 AND length(trim(approved_by_ref))>0 AND p_start IS NOT NULL AND p_start<=now() AND p_start+make_interval(months=>duration_months)>now()) THEN RAISE EXCEPTION 'Approved applicable retention rule and start are required'; END IF;
 INSERT INTO gym_private.member_purge_reviews(request_id,mode,rule_id,retention_start,review_reference,reviewer_ref)
 VALUES(p_request,p_mode,p_rule,p_start,p_reference,'operator:'||p_operator)
 ON CONFLICT(request_id) DO UPDATE SET mode=EXCLUDED.mode,rule_id=EXCLUDED.rule_id,retention_start=EXCLUDED.retention_start,review_reference=EXCLUDED.review_reference,reviewer_ref=EXCLUDED.reviewer_ref,reviewed_at=now();
END $$;
REVOKE ALL ON FUNCTION gym.review_member_purge(bigint,bigint,text,text,bigint,timestamptz) FROM PUBLIC;

-- 대상: gym.member_purge_plan()
-- [기능] 파기 대상은 탈퇴 접수 한 건으로 제한합니다. 외래 키와 접근 회수를 다시 확인합니다.
CREATE OR REPLACE FUNCTION gym.member_purge_plan(p_request bigint)
RETURNS jsonb LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,pg_temp AS $$
DECLARE r record; a bigint; m bigint; review record; reason text; contracts boolean; evidence record; snapshot jsonb;
BEGIN
 SELECT * INTO r FROM gym_private.deletion_requests WHERE id=p_request;
 IF NOT FOUND OR r.trigger_type<>'WITHDRAWAL' OR r.target_scope<>'MEMBER_SERVICE_AND_BACKUPS' OR r.subject_ref!~'^account:[1-9][0-9]{0,18}$' THEN RETURN jsonb_build_object('requestId',p_request,'ready',false,'reason','UNSUPPORTED_REQUEST'); END IF;
 SELECT * INTO evidence FROM gym_private.member_purge_evidence WHERE request_id=p_request;
 IF evidence.service_deleted_at IS NOT NULL THEN RETURN jsonb_build_object('requestId',p_request,'ready',false,'reason','LIVE_ALREADY_PURGED','serviceDeletedAt',evidence.service_deleted_at); END IF;
 a:=substring(r.subject_ref FROM 9)::bigint;
 SELECT id INTO m FROM gym.members WHERE account_id=a AND status='WITHDRAWN';
 IF m IS NULL OR NOT EXISTS(SELECT 1 FROM gym.accounts WHERE id=a AND status='WITHDRAWN') OR r.status NOT IN ('BLOCKED_ACCESS','EXCEPTION') THEN reason:='ACCESS_NOT_BLOCKED';
 ELSIF EXISTS(SELECT 1 FROM pg_constraint c JOIN pg_class t ON t.oid=c.conrelid JOIN pg_namespace ns ON ns.oid=t.relnamespace JOIN pg_class parent ON parent.oid=c.confrelid JOIN pg_namespace pns ON pns.oid=parent.relnamespace WHERE c.contype='f' AND ns.nspname='gym' AND pns.nspname='gym' AND t.relname<>ALL(ARRAY['account_roles','account_sessions','accounts','audit_events','auth_action_reasons','auth_challenges','auth_codes','auth_operations','calendar_open_intervals','calendar_overrides','checkin_devices','checkin_requests','content_incidents','gym_settings','job_runs','login_attempts','member_qr_credentials','members','membership_adjustments','memberships','mfa_enrollments','mfa_recovery_codes','notification_attempts','notification_jobs','notification_preference_versions','notification_preferences','notification_types','notifications','occupancy_windows','pause_policy_versions','pause_requests','policy_versions','post_image_data','post_images','post_revisions','post_video_links','posts','pt_booking_changes','pt_booking_events','pt_bookings','pt_charge_exceptions','pt_credit_entries','pt_holds','pt_journal_revisions','pt_journals','pt_pass_adjustments','pt_passes','push_deliveries','push_devices','reward_awards','reward_reviews','streak_evaluations','streak_states','trainer_assignments','trainer_date_schedule','trainer_slots','trainer_weekly_schedule','trainers','visit_revisions','visits','weekly_opening_hours'])) THEN reason:='SCHEMA_REVIEW_REQUIRED';
 ELSIF EXISTS(SELECT 1 FROM gym.account_roles WHERE account_id=a AND role IN ('OPERATOR','TRAINER')) OR EXISTS(SELECT 1 FROM gym.trainers WHERE account_id=a) OR EXISTS(SELECT 1 FROM gym.posts WHERE author_account_id=a) OR EXISTS(SELECT 1 FROM gym.accounts WHERE registered_by=a) OR EXISTS(SELECT 1 FROM gym.account_roles WHERE granted_by=a AND account_id<>a) OR EXISTS(SELECT 1 FROM gym.memberships WHERE registered_by=a) OR EXISTS(SELECT 1 FROM gym.pt_passes WHERE registered_by=a) OR EXISTS(SELECT 1 FROM gym.gym_settings WHERE updated_by=a) OR EXISTS(SELECT 1 FROM gym.pause_requests WHERE decided_by=a) THEN reason:='STAFF_HISTORY_REVIEW_REQUIRED';
 ELSIF EXISTS(SELECT 1 FROM gym.memberships WHERE member_id=m AND status='REGISTERED' AND current_expires_on>=(now() AT TIME ZONE 'Asia/Seoul')::date)
    OR EXISTS(SELECT 1 FROM gym.pt_passes WHERE member_id=m AND status='REGISTERED' AND (balance>0 OR held_count>0))
    OR EXISTS(SELECT 1 FROM gym.pt_bookings WHERE member_id=m AND status='CONFIRMED')
    OR EXISTS(SELECT 1 FROM gym.pause_requests WHERE member_id=m AND (status='REQUESTED' OR (status IN ('APPROVED','ACTIVE') AND actual_until>=(now() AT TIME ZONE 'Asia/Seoul')::date))) THEN reason:='SETTLEMENT_REQUIRED'; END IF;
 SELECT * INTO review FROM gym_private.member_purge_reviews WHERE request_id=p_request;
 contracts:=EXISTS(SELECT 1 FROM gym.memberships WHERE member_id=m) OR EXISTS(SELECT 1 FROM gym.pt_passes WHERE member_id=m) OR EXISTS(SELECT 1 FROM gym.pt_bookings WHERE member_id=m);
 IF reason IS NULL AND contracts AND review.request_id IS NULL THEN reason:='RETENTION_REVIEW_REQUIRED'; END IF;
 IF reason IS NULL AND review.mode='RETAIN' AND NOT EXISTS(SELECT 1 FROM gym_private.retention_rules WHERE id=review.rule_id AND enabled AND effective_from<=current_date AND record_category='MEMBER_CONTRACT' AND length(trim(legal_basis))>0 AND length(trim(approved_by_ref))>0 AND review.retention_start+make_interval(months=>duration_months)>now()) THEN reason:='RETENTION_RULE_UNAVAILABLE'; END IF;
 IF reason IS NULL AND review.mode='RETAIN' THEN
  -- [정의] 계약 근거만 허용 목록으로 추출합니다. 비밀번호·세션·출석·일지·자유 입력 사유는 분리보존하지 않습니다.
  SELECT jsonb_build_object('nameCiphertext',encode(display_name_ciphertext,'hex'),'phoneCiphertext',encode(phone_ciphertext,'hex'),'identityKeyRef',pii_key_ref,
    'facility',COALESCE((SELECT jsonb_agg(jsonb_build_object('startsOn',starts_on,'expiresOn',current_expires_on,'status',status) ORDER BY id) FROM gym.memberships WHERE member_id=m),'[]'),
    'pt',COALESCE((SELECT jsonb_agg(jsonb_build_object('balance',balance,'held',held_count,'status',status,'createdAt',created_at) ORDER BY id) FROM gym.pt_passes WHERE member_id=m),'[]'),
    'lessons',COALESCE((SELECT jsonb_agg(jsonb_build_object('startsAt',starts_at,'endsAt',ends_at,'status',status) ORDER BY id) FROM gym.pt_bookings WHERE member_id=m),'[]')) INTO snapshot FROM gym.accounts WHERE id=a;
 END IF;
 RETURN jsonb_build_object('requestId',p_request,'ready',reason IS NULL,'reason',COALESCE(reason,'READY'),'retain',COALESCE(review.mode='RETAIN',false),'snapshot',snapshot,'snapshotVersion',md5(jsonb_build_object('snapshot',snapshot,'review',to_jsonb(review))::text));
END $$;

CREATE OR REPLACE FUNCTION gym.member_purge_pending(p_limit integer DEFAULT 20)
RETURNS jsonb LANGUAGE sql SECURITY DEFINER SET search_path=pg_catalog,pg_temp AS $$
 SELECT COALESCE(jsonb_agg(gym.member_purge_plan(id)),'[]') FROM
 (SELECT r.id FROM gym_private.deletion_requests r LEFT JOIN gym_private.member_purge_evidence e ON e.request_id=r.id
  WHERE r.trigger_type='WITHDRAWAL' AND r.target_scope='MEMBER_SERVICE_AND_BACKUPS' AND r.status IN ('BLOCKED_ACCESS','EXCEPTION') AND e.service_deleted_at IS NULL ORDER BY r.requested_at,r.id LIMIT greatest(1,least(p_limit,100))) pending;
$$;

-- 대상: gym.run_member_purge()
-- [기능] 별도 작업자만 호출합니다. 한 요청의 삭제와 증거는 같은 트랜잭션으로 확정합니다.
CREATE OR REPLACE FUNCTION gym.run_member_purge(p_request bigint,p_options jsonb)
RETURNS jsonb LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,pg_temp AS $$
DECLARE r record; review record; rule record; plan jsonb; a bigint; m bigint; kept bigint; counts jsonb:='{}'; phone_hash bytea; changed bigint; entry record; error_code text;
 bookings bigint[]; journals bigint[]; jobs bigint[]; notices bigint[]; deliveries bigint[]; visits bigint[]; qrs bigint[]; audits bigint[]; passes bigint[];
BEGIN
 SELECT * INTO r FROM gym_private.deletion_requests WHERE id=p_request FOR UPDATE;
 IF NOT FOUND THEN RETURN jsonb_build_object('requestId',p_request,'status','SKIPPED','reason','REQUEST_NOT_FOUND'); END IF;
 IF r.trigger_type<>'WITHDRAWAL' OR r.target_scope<>'MEMBER_SERVICE_AND_BACKUPS' OR r.status NOT IN ('BLOCKED_ACCESS','EXCEPTION') THEN RETURN jsonb_build_object('requestId',p_request,'status','SKIPPED','reason','UNSUPPORTED_REQUEST'); END IF;
 INSERT INTO gym_private.member_purge_evidence(request_id) VALUES(p_request) ON CONFLICT DO NOTHING;
 -- [처리 흐름] 업무와 같은 계정→회원 순서로 잠가 정산 변경·재시도와 경쟁하지 않게 합니다.
 IF r.subject_ref!~'^account:[1-9][0-9]{0,18}$' THEN RETURN jsonb_build_object('requestId',p_request,'status','SKIPPED','reason','UNSUPPORTED_REQUEST'); END IF;
 a:=substring(r.subject_ref FROM 9)::bigint;
 PERFORM 1 FROM gym.accounts WHERE id=a FOR UPDATE;
 SELECT id INTO m FROM gym.members WHERE account_id=a FOR UPDATE;
 plan:=gym.member_purge_plan(p_request);
 IF plan->>'reason'='LIVE_ALREADY_PURGED' THEN RETURN plan-'snapshot'; END IF;
 IF NOT COALESCE((plan->>'ready')::boolean,false) THEN
  UPDATE gym_private.deletion_requests SET status='EXCEPTION',exception_reason_code=plan->>'reason',responsible_ref='privacy-desk',exception_end_condition='Resolve the recorded reason and retry this request' WHERE id=p_request;
  RETURN plan-'snapshot';
 END IF;
 UPDATE gym_private.member_purge_evidence SET attempts=attempts+1,updated_at=now() WHERE request_id=p_request;
 BEGIN
  IF (COALESCE(p_options->>'anonymousName','')!~'^[0-9a-f]{56,}$' OR length(p_options->>'anonymousName')>1024) OR (COALESCE(p_options->>'emptyPhone','')!~'^[0-9a-f]{56,}$' OR length(p_options->>'emptyPhone')>1024) OR COALESCE(p_options->>'lookup','')!~'^[0-9a-f]{64}$' THEN RAISE EXCEPTION 'Invalid anonymization values'; END IF;
  SELECT * INTO review FROM gym_private.member_purge_reviews WHERE request_id=p_request FOR UPDATE;
  IF review.mode='RETAIN' THEN
   IF p_options->>'snapshotVersion' IS DISTINCT FROM plan->>'snapshotVersion' THEN RAISE EXCEPTION 'Retention snapshot changed; reload the plan'; END IF;
   SELECT * INTO rule FROM gym_private.retention_rules WHERE id=review.rule_id FOR SHARE;
   IF COALESCE(p_options->>'retentionCiphertext','')!~'^[0-9a-f]{56,}$' OR (p_options->>'retentionKeyRef') IS DISTINCT FROM ('local-retention:'||p_request) THEN RAISE EXCEPTION 'Encrypted retention snapshot required'; END IF;
   INSERT INTO gym_private.retained_records(rule_id,subject_ref,purpose,retention_starts_at,retain_until,payload_ciphertext,key_ref,status)
   VALUES(rule.id,'withdrawal:'||p_request,'MEMBER_CONTRACT',review.retention_start,review.retention_start+make_interval(months=>rule.duration_months),decode(p_options->>'retentionCiphertext','hex'),p_options->>'retentionKeyRef','RETAINED') RETURNING id INTO kept;
  END IF;
  UPDATE gym_private.deletion_requests SET status='PURGING',exception_reason_code=NULL,exception_end_condition=NULL,responsible_ref='privacy-worker' WHERE id=p_request;
  SELECT phone_lookup_hmac INTO phone_hash FROM gym.accounts WHERE id=a;
  SELECT array_agg(id) INTO bookings FROM gym.pt_bookings WHERE member_id=m;
  SELECT array_agg(id) INTO journals FROM gym.pt_journals WHERE member_id=m;
  SELECT array_agg(id) INTO visits FROM gym.visits WHERE member_id=m;
  SELECT array_agg(id) INTO qrs FROM gym.member_qr_credentials WHERE member_id=m;
  SELECT array_agg(id) INTO passes FROM gym.memberships WHERE member_id=m;
  SELECT array_agg(id) INTO jobs FROM gym.notification_jobs WHERE recipient_account_id=a OR booking_id=ANY(bookings) OR membership_id=ANY(passes) OR pt_pass_id IN(SELECT id FROM gym.pt_passes WHERE member_id=m) OR pause_request_id IN(SELECT id FROM gym.pause_requests WHERE member_id=m) OR reward_award_id IN(SELECT id FROM gym.reward_awards WHERE member_id=m) OR booking_change_id IN(SELECT id FROM gym.pt_booking_changes WHERE booking_id=ANY(bookings));
  SELECT array_agg(id) INTO notices FROM gym.notifications WHERE recipient_account_id=a OR job_id=ANY(jobs);
  SELECT array_agg(id) INTO deliveries FROM gym.push_deliveries WHERE notification_id=ANY(notices) OR push_device_id IN(SELECT id FROM gym.push_devices WHERE account_id=a);
  SELECT array_agg(id) INTO audits FROM gym.audit_events WHERE actor_account_id=a OR (target_type='ACCOUNT' AND target_id=a::text) OR (target_type='MEMBERSHIP' AND target_id=ANY(passes::text[]));
  -- [처리 흐름] 자식→부모 순서입니다. 알 수 없는 새 참조가 있으면 FK 오류로 이 요청 전체를 원복합니다.
  FOR entry IN SELECT * FROM (VALUES
   (1,'notification_attempts','delivery_id=ANY($10)'),(2,'push_deliveries','id=ANY($10)'),(3,'notifications','id=ANY($9)'),(4,'notification_jobs','id=ANY($8)'),
   (5,'push_devices','account_id=$1'),(6,'notification_preferences','account_id=$1'),(7,'notification_preference_versions','account_id=$1'),
   (8,'content_incidents','journal_id=ANY($5) OR reported_by=$1'),(9,'pt_journal_revisions','journal_id=ANY($5)'),(10,'pt_journals','id=ANY($5)'),
   (11,'pt_booking_changes','booking_id=ANY($4)'),(12,'pt_booking_events','booking_id=ANY($4)'),(13,'pt_credit_entries','member_id=$2'),(14,'pt_charge_exceptions','booking_id=ANY($4)'),(15,'pt_holds','member_id=$2'),
   (16,'checkin_requests','visit_id=ANY($6) OR qr_credential_id=ANY($7)'),(17,'visit_revisions','visit_id=ANY($6)'),(18,'visits','id=ANY($6)'),(19,'occupancy_windows','member_id=$2'),
   (20,'membership_adjustments','member_id=$2'),(21,'pt_pass_adjustments','member_id=$2'),(22,'reward_reviews','member_id=$2'),(23,'reward_awards','member_id=$2'),(24,'streak_evaluations','member_id=$2'),(25,'streak_states','member_id=$2'),
   (26,'pt_bookings','id=ANY($4)'),(27,'trainer_assignments','member_id=$2'),(28,'pause_requests','member_id=$2'),(29,'pt_passes','member_id=$2'),(30,'memberships','member_id=$2'),
   (31,'member_qr_credentials','id=ANY($7)'),(32,'mfa_recovery_codes','enrollment_id IN(SELECT id FROM gym.mfa_enrollments WHERE account_id=$1)'),(33,'mfa_enrollments','account_id=$1'),
   (34,'auth_codes','account_id=$1'),(35,'auth_challenges','account_id=$1'),(36,'account_sessions','account_id=$1'),(37,'login_attempts','account_id=$1 OR login_fingerprint=$12'),(38,'account_roles','account_id=$1'),
   (39,'auth_action_reasons','audit_id=ANY($11)'),(40,'auth_operations','scope=''account:''||$1 OR path LIKE ''/admin/accounts/''||$1||''/%'''),(41,'members','id=$2')
  ) ordered(step,table_name,predicate) ORDER BY step LOOP
   EXECUTE format('DELETE FROM gym.%I WHERE %s',entry.table_name,entry.predicate) USING a,m,p_request,bookings,journals,visits,qrs,jobs,notices,deliveries,audits,phone_hash;
   GET DIAGNOSTICS changed=ROW_COUNT;counts:=counts||jsonb_build_object(entry.table_name,changed);
  END LOOP;
  -- [정의] 다른 기록의 행위자 FK를 위해 계정 번호만 남깁니다. 원래 이름·번호·인증 정보·가입 시각은 제거합니다.
  UPDATE gym.accounts SET phone_ciphertext=decode(p_options->>'emptyPhone','hex'),display_name_ciphertext=decode(p_options->>'anonymousName','hex'),phone_lookup_hmac=decode(p_options->>'lookup','hex'),password_hash=NULL,registered_by=NULL,age_14_verified_at=NULL,age_14_verified_by=NULL,password_changed_at=NULL,locked_until=NULL,created_at=now(),updated_at=now() WHERE id=a;
  UPDATE gym.audit_events SET actor_account_id=CASE WHEN actor_account_id=a THEN NULL ELSE actor_account_id END,target_type='PRIVACY_REQUEST',target_id=p_request::text,safe_metadata='{}' WHERE id=ANY(audits);
  counts:=counts||jsonb_build_object('ACCOUNT_PROFILE',1,'AUDIT_MINIMIZED',COALESCE(cardinality(audits),0));
  FOR entry IN SELECT key FROM jsonb_each(counts) LOOP
   INSERT INTO gym_private.deletion_manifest(request_id,resource_type,opaque_resource_ref,access_blocked_at,live_deleted_at)
   VALUES(p_request,entry.key,'withdrawal:'||p_request,r.requested_at,now()) ON CONFLICT(request_id,resource_type,opaque_resource_ref) DO UPDATE SET live_deleted_at=EXCLUDED.live_deleted_at;
  END LOOP;
  UPDATE gym_private.member_purge_evidence SET service_deleted_at=now(),retained_record_id=kept,row_counts=counts,last_error_code=NULL,updated_at=now() WHERE request_id=p_request;
  -- [기능] 공통 개발용 키와 백업을 실제 폐기하지 않았으므로 완료로 바꾸지 않습니다.
  UPDATE gym_private.deletion_requests SET status='EXCEPTION',exception_reason_code='BACKUP_AND_KEY_EVIDENCE_REQUIRED',responsible_ref='privacy-backup-operator',exception_end_condition='Reconcile all backup copies and key evidence before marking complete' WHERE id=p_request;
  INSERT INTO gym.job_runs(job_type,operation_key,status,finished_at,last_success_at) VALUES('PURGE','privacy-live-v1:'||p_request,'SUCCEEDED',now(),now()) ON CONFLICT(operation_key) DO UPDATE SET status='SUCCEEDED',finished_at=now(),last_success_at=now(),error_code=NULL;
  RETURN jsonb_build_object('requestId',p_request,'status','LIVE_PURGED','overallComplete',false,'retained',kept IS NOT NULL,'counts',counts);
 EXCEPTION WHEN OTHERS THEN
  GET STACKED DIAGNOSTICS error_code=RETURNED_SQLSTATE;
  UPDATE gym_private.member_purge_evidence SET last_error_code=error_code,updated_at=now() WHERE request_id=p_request;
  UPDATE gym_private.deletion_requests SET status='EXCEPTION',exception_reason_code='LIVE_PURGE_FAILED',responsible_ref='privacy-worker',exception_end_condition='Inspect the safe SQLSTATE and retry after correction' WHERE id=p_request;
  INSERT INTO gym.job_runs(job_type,operation_key,status,finished_at,error_code) VALUES('PURGE','privacy-live-v1:'||p_request,'FAILED',now(),error_code) ON CONFLICT(operation_key) DO UPDATE SET status='FAILED',finished_at=now(),error_code=EXCLUDED.error_code;
  RETURN jsonb_build_object('requestId',p_request,'status','FAILED','errorCode',error_code);
 END;
END $$;

-- [정의] 실행 역할은 함수만 호출합니다. 원장 정정 예외 권한은 NOLOGIN 함수 소유자에게만 둡니다.
GRANT SELECT,DELETE ON gym.notification_attempts,gym.push_deliveries,gym.notifications,gym.notification_jobs,gym.push_devices,gym.notification_preferences,gym.notification_preference_versions,gym.content_incidents,gym.pt_journal_revisions,gym.pt_journals,gym.pt_booking_changes,gym.pt_booking_events,gym.pt_credit_entries,gym.pt_charge_exceptions,gym.pt_holds,gym.checkin_requests,gym.visit_revisions,gym.visits,gym.occupancy_windows,gym.membership_adjustments,gym.pt_pass_adjustments,gym.reward_reviews,gym.reward_awards,gym.streak_evaluations,gym.streak_states,gym.pt_bookings,gym.trainer_assignments,gym.pause_requests,gym.pt_passes,gym.memberships,gym.member_qr_credentials,gym.mfa_recovery_codes,gym.mfa_enrollments,gym.auth_codes,gym.auth_challenges,gym.account_sessions,gym.login_attempts,gym.account_roles,gym.auth_action_reasons,gym.auth_operations,gym.members TO gym_privacy_executor;
GRANT SELECT,UPDATE ON gym.accounts,gym.audit_events TO gym_privacy_executor;
GRANT SELECT ON gym.trainers,gym.posts,gym.gym_settings TO gym_privacy_executor;
GRANT SELECT,INSERT,UPDATE ON gym.job_runs TO gym_privacy_executor;
GRANT USAGE,SELECT ON SEQUENCE gym.job_runs_id_seq TO gym_privacy_executor;
ALTER FUNCTION gym.member_purge_plan(bigint) OWNER TO gym_privacy_executor;
ALTER FUNCTION gym.member_purge_pending(integer) OWNER TO gym_privacy_executor;
ALTER FUNCTION gym.run_member_purge(bigint,jsonb) OWNER TO gym_privacy_executor;
REVOKE ALL ON FUNCTION gym.member_purge_plan(bigint),gym.member_purge_pending(integer),gym.run_member_purge(bigint,jsonb) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION gym.member_purge_plan(bigint),gym.member_purge_pending(integer),gym.run_member_purge(bigint,jsonb) TO gym_privacy_worker;
COMMIT;
