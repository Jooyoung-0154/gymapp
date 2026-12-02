-- 대상: 024_local_privacy_completion.sql
-- 별도 백업이 없다고 명시한 로컬 실습 범위의 실제 확인 근거만 완료 판정에 사용합니다.
BEGIN;
CREATE TABLE IF NOT EXISTS gym_private.local_backup_scopes(
 id uuid PRIMARY KEY,
 source_database text NOT NULL,
 root_fingerprint text NOT NULL CHECK(root_fingerprint ~ '^[0-9a-f]{64}$'),
 external_none_declared_at timestamptz NOT NULL,
 active boolean NOT NULL DEFAULT true,
 valid boolean NOT NULL DEFAULT false,
 last_verified_at timestamptz,
 invalid_reason text
);
CREATE UNIQUE INDEX IF NOT EXISTS local_backup_scope_active ON gym_private.local_backup_scopes(source_database) WHERE active;
CREATE TABLE IF NOT EXISTS gym_private.local_privacy_completion(
 request_id bigint PRIMARY KEY REFERENCES gym_private.deletion_requests,
 scope_id uuid NOT NULL REFERENCES gym_private.local_backup_scopes,
 profile_fingerprint text NOT NULL CHECK(profile_fingerprint ~ '^[0-9a-f]{64}$'),
 inventory_fingerprint text NOT NULL CHECK(inventory_fingerprint ~ '^[0-9a-f]{64}$'),
 ledger_digest text NOT NULL CHECK(ledger_digest ~ '^[0-9a-f]{64}$'),
 retention_key_state text NOT NULL CHECK(retention_key_state IN ('NONE','RETAINED_VALID','EXPIRED_REMOVED')),
 valid boolean NOT NULL DEFAULT true,
 verified_at timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE gym_private.local_privacy_completion ADD COLUMN IF NOT EXISTS valid boolean NOT NULL DEFAULT true;
GRANT SELECT,INSERT,UPDATE ON gym_private.local_backup_scopes,gym_private.local_privacy_completion TO gym_privacy_executor;

-- 대상: gym.local_privacy_subject()
-- [기능] 일반 앱이 아닌 작업자만 원본 정리 상태와 로컬 키 확인에 필요한 암호문을 조회합니다.
CREATE OR REPLACE FUNCTION gym.local_privacy_subject(p_request bigint)
RETURNS jsonb LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,pg_temp AS $$
DECLARE r record;a record;e record;retained record;
BEGIN
 SELECT * INTO r FROM gym_private.deletion_requests WHERE id=p_request AND trigger_type='WITHDRAWAL' AND target_scope='MEMBER_SERVICE_AND_BACKUPS';
 IF NOT FOUND THEN RETURN jsonb_build_object('ready',false,'reason','UNSUPPORTED_REQUEST'); END IF;
 SELECT * INTO e FROM gym_private.member_purge_evidence WHERE request_id=p_request;
 SELECT * INTO a FROM gym.accounts WHERE r.subject_ref='account:'||id;
 IF a.id IS NULL OR e.service_deleted_at IS NULL OR e.last_error_code IS NOT NULL OR a.status<>'WITHDRAWN' OR a.password_hash IS NOT NULL
  OR EXISTS(SELECT 1 FROM gym.members WHERE account_id=a.id)
  OR EXISTS(SELECT 1 FROM gym.account_sessions WHERE account_id=a.id)
  OR EXISTS(SELECT 1 FROM gym.member_qr_credentials q JOIN gym.members m ON m.id=q.member_id WHERE m.account_id=a.id)
  OR EXISTS(SELECT 1 FROM gym.push_devices WHERE account_id=a.id)
  OR EXISTS(SELECT 1 FROM gym.auth_codes WHERE account_id=a.id)
  OR EXISTS(SELECT 1 FROM gym.mfa_enrollments WHERE account_id=a.id)
  OR EXISTS(SELECT 1 FROM gym.account_roles WHERE account_id=a.id)
  OR NOT EXISTS(SELECT 1 FROM gym_private.deletion_manifest WHERE request_id=p_request)
  OR EXISTS(SELECT 1 FROM gym_private.deletion_manifest WHERE request_id=p_request AND live_deleted_at IS NULL)
 THEN RETURN jsonb_build_object('ready',false,'reason','LIVE_EVIDENCE_REQUIRED'); END IF;
 SELECT * INTO retained FROM gym_private.retained_records WHERE id=e.retained_record_id;
 RETURN jsonb_build_object('ready',true,'requestId',p_request,'status',r.status,'reason',r.exception_reason_code,'serviceDeletedAt',e.service_deleted_at,
  'profileFingerprint',encode(sha256(convert_to(encode(a.display_name_ciphertext,'hex')||':'||encode(a.phone_ciphertext,'hex')||':'||encode(a.phone_lookup_hmac,'hex'),'UTF8')),'hex'),
  'nameCiphertext',encode(a.display_name_ciphertext,'hex'),'phoneCiphertext',encode(a.phone_ciphertext,'hex'),
  'retention',CASE WHEN retained.id IS NULL THEN NULL ELSE jsonb_build_object('id',retained.id::text,'status',retained.status,'until',retained.retain_until,'expired',retained.retain_until<=now(),'keyRef',retained.key_ref,'ciphertext',encode(retained.payload_ciphertext,'hex')) END);
END $$;

CREATE OR REPLACE FUNCTION gym.local_privacy_scope_invalid(p_scope uuid,p_reason text)
RETURNS void LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,pg_temp AS $$
BEGIN
 UPDATE gym_private.local_backup_scopes SET valid=false,invalid_reason=CASE WHEN p_reason IN ('UNKNOWN_BACKUP_FILES','SCOPE_MISMATCH','LIVE_EVIDENCE_REQUIRED','KEY_CHECK_FAILED','LEDGER_CHECK_FAILED') THEN p_reason ELSE 'VERIFICATION_FAILED' END WHERE id=p_scope AND source_database=current_database();
 UPDATE gym_private.local_privacy_completion SET valid=false WHERE scope_id=p_scope;
END $$;

CREATE OR REPLACE FUNCTION gym.local_privacy_scope_state(p_scope uuid)
RETURNS jsonb LANGUAGE sql SECURITY DEFINER SET search_path=pg_catalog,pg_temp AS $$
 SELECT jsonb_build_object('id',id::text,'rootFingerprint',root_fingerprint,'valid',valid,'noExternalBackupsDeclared',external_none_declared_at IS NOT NULL,'invalidReason',invalid_reason,'expectedLedgerDigests',COALESCE((SELECT jsonb_agg(ledger_digest) FROM gym_private.local_privacy_completion WHERE scope_id=p_scope),'[]'))
 FROM gym_private.local_backup_scopes WHERE id=p_scope AND source_database=current_database() AND active;
$$;

-- 대상: gym.finalize_local_privacy()
-- [처리 흐름] 실제 파일 확인을 한 전용 작업자의 근거와 현재 원본 상태를 다시 대조합니다.
CREATE OR REPLACE FUNCTION gym.finalize_local_privacy(p_request bigint,p_scope uuid,p_evidence jsonb)
RETURNS jsonb LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,pg_temp AS $$
DECLARE r record;s record;subject jsonb;retained_id bigint;key_state text;
BEGIN
 SELECT * INTO s FROM gym_private.local_backup_scopes WHERE id=p_scope AND source_database=current_database() AND active FOR UPDATE;
 IF NOT FOUND OR s.external_none_declared_at IS NULL OR s.root_fingerprint IS DISTINCT FROM p_evidence->>'rootFingerprint' OR p_evidence->>'scope' IS DISTINCT FROM 'LOCAL_PRACTICE_NO_BACKUPS' OR p_evidence->>'inventoryState' IS DISTINCT FROM 'EMPTY_VERIFIED' THEN RAISE EXCEPTION 'Registered local scope and empty inventory evidence required'; END IF;
 SELECT * INTO r FROM gym_private.deletion_requests WHERE id=p_request FOR UPDATE;
 IF NOT FOUND OR (r.status<>'COMPLETED' AND (r.status<>'EXCEPTION' OR r.exception_reason_code IS DISTINCT FROM 'BACKUP_AND_KEY_EVIDENCE_REQUIRED')) THEN RAISE EXCEPTION 'Live purge must precede completion'; END IF;
 PERFORM 1 FROM gym.accounts WHERE r.subject_ref='account:'||id FOR UPDATE;
 subject:=gym.local_privacy_subject(p_request);
 IF NOT COALESCE((subject->>'ready')::boolean,false) OR subject->>'profileFingerprint' IS DISTINCT FROM p_evidence->>'profileFingerprint' THEN RAISE EXCEPTION 'Live evidence changed'; END IF;
 IF COALESCE(p_evidence->>'inventoryFingerprint','')!~'^[0-9a-f]{64}$' OR COALESCE(p_evidence->>'ledgerDigest','')!~'^[0-9a-f]{64}$' OR p_evidence->>'sharedKeyAction' IS DISTINCT FROM 'RETAINED_FOR_OTHER_MEMBERS' THEN RAISE EXCEPTION 'Signed ledger and key verification required'; END IF;
 key_state:=p_evidence->>'retentionKeyState';
 SELECT retained_record_id INTO retained_id FROM gym_private.member_purge_evidence WHERE request_id=p_request FOR UPDATE;
 IF retained_id IS NULL THEN
  IF key_state IS DISTINCT FROM 'NONE' THEN RAISE EXCEPTION 'Unexpected retained key evidence'; END IF;
 ELSE
  PERFORM 1 FROM gym_private.retained_records WHERE id=retained_id FOR UPDATE;
  IF EXISTS(SELECT 1 FROM gym_private.retained_records WHERE id=retained_id AND status='RETAINED' AND retain_until>now()) THEN
   IF key_state IS DISTINCT FROM 'RETAINED_VALID' THEN RAISE EXCEPTION 'Unexpired retained key must remain readable'; END IF;
  ELSE
   IF key_state IS DISTINCT FROM 'EXPIRED_REMOVED' THEN RAISE EXCEPTION 'Expired key file removal evidence required'; END IF;
   UPDATE gym_private.retained_records SET payload_ciphertext=NULL,key_ref=NULL,status='DESTROYED',destroyed_at=COALESCE(destroyed_at,now()) WHERE id=retained_id AND retain_until<=now();
  END IF;
 END IF;
 INSERT INTO gym_private.local_privacy_completion(request_id,scope_id,profile_fingerprint,inventory_fingerprint,ledger_digest,retention_key_state)
 VALUES(p_request,p_scope,p_evidence->>'profileFingerprint',p_evidence->>'inventoryFingerprint',p_evidence->>'ledgerDigest',key_state)
 ON CONFLICT(request_id) DO UPDATE SET scope_id=EXCLUDED.scope_id,profile_fingerprint=EXCLUDED.profile_fingerprint,inventory_fingerprint=EXCLUDED.inventory_fingerprint,ledger_digest=EXCLUDED.ledger_digest,retention_key_state=EXCLUDED.retention_key_state,valid=true,verified_at=now();
 UPDATE gym_private.local_backup_scopes SET valid=true,last_verified_at=now(),invalid_reason=NULL WHERE id=p_scope;
 UPDATE gym_private.deletion_requests SET status='COMPLETED',completed_at=COALESCE(completed_at,now()),exception_reason_code=NULL,exception_end_condition=NULL,responsible_ref='privacy-local-verifier' WHERE id=p_request;
 -- [정의] 백업이 없음을 확인한 것이므로 파일/공통 키를 폐기했다는 날짜는 만들지 않습니다.
 RETURN jsonb_build_object('requestId',p_request::text,'status','COMPLETED','scope','LOCAL_PRACTICE_NO_BACKUPS','verifiedAt',now(),'retentionKeyState',key_state);
END $$;

ALTER FUNCTION gym.local_privacy_subject(bigint) OWNER TO gym_privacy_executor;
ALTER FUNCTION gym.local_privacy_scope_invalid(uuid,text) OWNER TO gym_privacy_executor;
ALTER FUNCTION gym.local_privacy_scope_state(uuid) OWNER TO gym_privacy_executor;
ALTER FUNCTION gym.finalize_local_privacy(bigint,uuid,jsonb) OWNER TO gym_privacy_executor;
REVOKE ALL ON FUNCTION gym.local_privacy_subject(bigint),gym.local_privacy_scope_invalid(uuid,text),gym.local_privacy_scope_state(uuid),gym.finalize_local_privacy(bigint,uuid,jsonb) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION gym.local_privacy_subject(bigint),gym.local_privacy_scope_invalid(uuid,text),gym.local_privacy_scope_state(uuid),gym.finalize_local_privacy(bigint,uuid,jsonb) TO gym_privacy_worker;
COMMIT;
