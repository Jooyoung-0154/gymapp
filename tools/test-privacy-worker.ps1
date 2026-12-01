# [목적] 구조만 복사한 임시 DB와 별도 키 경로에서 원본 파기 작업자를 검증하고 정리합니다.
#Requires -Version 7.2
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'privacy-worker-common.ps1')
$taskRoot = Split-Path $PSScriptRoot -Parent
$validationRoot = (Resolve-Path -LiteralPath (Join-Path $taskRoot '.validation')).Path
$admin = Get-Content -LiteralPath (Join-Path $validationRoot 'dev-postgres/connection.json') -Raw -Encoding utf8 | ConvertFrom-Json
$workerSecret = Get-Content -LiteralPath (Join-Path $validationRoot 'privacy-worker/connection.json') -Raw -Encoding utf8 | ConvertFrom-Json
$testDatabase = 'gym_test_' + [guid]::NewGuid().ToString('N')
$runDirectory = Join-Path $validationRoot $testDatabase
$created = $false
$savedPassword = $env:PGPASSWORD
$appKey = [Convert]::FromBase64String((Get-Content -LiteralPath (Join-Path $validationRoot 'app/secrets.json') -Raw -Encoding utf8 | ConvertFrom-Json).encryptionKey)
$testOwner = $admin | Select-Object *
$testOwner.database = $testDatabase
$testWorker = $workerSecret | Select-Object *
$testWorker.database = $testDatabase
$checks = 0
function Assert-Privacy($Condition,[string]$Message) { if (!$Condition) { throw $Message } }
function Owner-Sql([string]$Sql) { Invoke-PrivacySql $testOwner $Sql }
function Worker-Sql([string]$Sql) { Invoke-PrivacySql $testWorker $Sql }
function Read-Owner([string]$Sql) { Owner-Sql $Sql | ConvertFrom-Json }
function Check-Privacy([string]$Name,[scriptblock]$Body) { & $Body; $script:checks++; Write-Output "PASS $Name" }
function Open-PrivacyCipher([string]$Hex,[byte[]]$Key) {
    $bytes = [Convert]::FromHexString($Hex)
    $length = $bytes.Length-28
    $plain = [byte[]]::new($length)
    $cipher = [byte[]]::new($length)
    [Array]::Copy($bytes,12,$cipher,0,$length)
    $aes = [Security.Cryptography.AesGcm]::new($Key)
    try { $aes.Decrypt($bytes[0..11],$cipher,$bytes[($bytes.Length-16)..($bytes.Length-1)],$plain); return [Text.Encoding]::UTF8.GetString($plain) }
    finally { $aes.Dispose();[Array]::Clear($plain,0,$plain.Length) }
}
function Invoke-TestWorker($Fixture,[switch]$Execute) {
    $output = & (Join-Path $PSScriptRoot 'run-privacy-worker.ps1') -WorkerConfig (Join-Path $runDirectory 'connection.json') -RequestId $Fixture.request -Execute:$Execute
    return ($output -join "`n") | ConvertFrom-Json
}
function Review-TestFixture($Fixture,[long]$Rule=0) {
    if ($Rule) {
        & (Join-Path $PSScriptRoot 'review-privacy-request.ps1') -OwnerConfig (Join-Path $runDirectory 'owner.json') -RequestId $Fixture.request -OperatorAccountId $operatorId -ReviewReference 'TEST-ONLY-REVIEW' -RetentionRuleId $Rule -RetentionStart ([DateTimeOffset]::UtcNow.AddDays(-1).ToString('o')) | Out-Null
    } else {
        & (Join-Path $PSScriptRoot 'review-privacy-request.ps1') -OwnerConfig (Join-Path $runDirectory 'owner.json') -RequestId $Fixture.request -OperatorAccountId $operatorId -ReviewReference 'TEST-ONLY-REVIEW' -NoRetention | Out-Null
    }
}
function New-PrivacyFixture([ValidateSet('Empty','Rich','Open')][string]$Kind='Empty') {
    $name = Protect-PrivacyText 'TEST privacy member' $appKey
    $phone = Protect-PrivacyText '01000000000' $appKey
    $body = Protect-PrivacyText 'TEST journal body' $appKey
    $lookup = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)).ToLowerInvariant()
    $sql = @'
CREATE TEMP TABLE fixture_result(value jsonb);
DO $fixture$
DECLARE a bigint;m bigint;r bigint;pol bigint;pass bigint;pt bigint;trainer_account bigint;trainer bigint;assignment bigint;slot bigint;booking bigint;journal bigint;session bigint;qr bigint;window_id bigint;visit bigint;device bigint;notice bigint;push bigint;delivery bigint;evaluation bigint;award bigint;moment timestamptz:=date_trunc('day',now())-interval '2 days'+interval '10 hours';
BEGIN
 INSERT INTO gym.accounts(phone_lookup_hmac,phone_ciphertext,display_name_ciphertext,pii_key_ref,status) VALUES(decode('__LOOKUP__','hex'),decode('__PHONE__','hex'),decode('__NAME__','hex'),'local-dev','WITHDRAWN') RETURNING id INTO a;
 INSERT INTO gym.members(account_id,status) VALUES(a,'WITHDRAWN') RETURNING id INTO m;
 IF '__KIND__'<>'Empty' THEN
  SELECT id INTO pol FROM gym.policy_versions WHERE effective_from<=now() AND (effective_until IS NULL OR effective_until>now()) ORDER BY id LIMIT 1;
  IF pol IS NULL THEN INSERT INTO gym.policy_versions(version_name,effective_from,requirements_version,values_snapshot,changed_by,reason) VALUES('TEST-'||a,now(),'test','{}',__OPERATOR__,'TEST') RETURNING id INTO pol; END IF;
  INSERT INTO gym.memberships(member_id,original_starts_on,original_expires_on,starts_on,current_expires_on,status,registered_by,policy_version_id)
  VALUES(m,current_date-30,current_date-2,current_date-30,CASE WHEN '__KIND__'='Open' THEN current_date+30 ELSE current_date-1 END,'REGISTERED',__OPERATOR__,pol) RETURNING id INTO pass;
 END IF;
 IF '__KIND__'='Rich' THEN
  INSERT INTO gym.accounts(phone_lookup_hmac,phone_ciphertext,display_name_ciphertext,pii_key_ref,password_hash,status) VALUES(decode(md5('trainer'||a),'hex'),decode('__PHONE__','hex'),decode('__NAME__','hex'),'local-dev','TEST-ONLY-UNUSED','ACTIVE') RETURNING id INTO trainer_account;
  INSERT INTO gym.trainers(account_id,status) VALUES(trainer_account,'ACTIVE') RETURNING id INTO trainer;
  INSERT INTO gym.pt_passes(member_id,balance,held_count,status,registered_by,policy_version_id) VALUES(m,0,0,'REGISTERED',__OPERATOR__,pol) RETURNING id INTO pt;
  INSERT INTO gym.trainer_assignments(member_id,trainer_id,effective_from,changed_by,reason) VALUES(m,trainer,moment-interval '1 day',__OPERATOR__,'TEST') RETURNING id INTO assignment;
  INSERT INTO gym.trainer_slots(trainer_id,starts_at,ends_at,status,created_by) VALUES(trainer,moment,moment+interval '1 hour','PUBLISHED',__OPERATOR__) RETURNING id INTO slot;
  INSERT INTO gym.pt_bookings(member_id,trainer_id,assignment_id,slot_id,pt_pass_id,starts_at,ends_at,status,charge_due_at,policy_version_id) VALUES(m,trainer,assignment,slot,pt,moment,moment+interval '1 hour','ENDED',moment+interval '1 hour',pol) RETURNING id INTO booking;
  INSERT INTO gym.pt_holds(booking_id,member_id,pt_pass_id,status,resolved_at) VALUES(booking,m,pt,'CONSUMED',now());
  INSERT INTO gym.pt_credit_entries(member_id,pt_pass_id,kind,delta,balance_before,balance_after,operation_key,reason) VALUES(m,pt,'GRANT',1,0,1,'TEST-GRANT-'||m,'TEST');
  INSERT INTO gym.pt_credit_entries(member_id,pt_pass_id,booking_id,kind,delta,balance_before,balance_after,operation_key,reason) VALUES(m,pt,booking,'CONSUME',-1,1,0,'TEST-CONSUME-'||m,'TEST');
  INSERT INTO gym.pt_booking_events(booking_id,event_type,actor_account_id,operation_key,reason,after_values) VALUES(booking,'CREATED',a,'TEST-BOOKING-'||m,'TEST','{}');
  INSERT INTO gym.pt_journals(booking_id,member_id,author_trainer_id,body_ciphertext,body_char_count,encryption_key_ref,status) VALUES(booking,m,trainer,decode('__BODY__','hex'),17,'local-dev','VISIBLE') RETURNING id INTO journal;
  INSERT INTO gym.pt_journal_revisions(journal_id,version,body_ciphertext,body_char_count,editor_account_id,reason_code) VALUES(journal,1,decode('__BODY__','hex'),17,trainer_account,'TEST');
  INSERT INTO gym.account_sessions(account_id,token_hash,privilege,security_version,last_seen_at,expires_at,revoked_at) VALUES(a,decode(md5('session'||a),'hex'),'STANDARD',1,now(),now()+interval '30 days',now()) RETURNING id INTO session;
  INSERT INTO gym.member_qr_credentials(member_id,session_id,token_hash,issued_at,expires_at,revoked_at) VALUES(m,session,decode(md5('qr'||a),'hex'),now(),now()+interval '60 seconds',now()) RETURNING id INTO qr;
  INSERT INTO gym.checkin_devices(name,credential_hash,status,registered_by) VALUES('TEST scanner',decode(md5('scanner'||a),'hex'),'ACTIVE',__OPERATOR__) RETURNING id INTO device;
  INSERT INTO gym.occupancy_windows(member_id,starts_at,ends_at,status) VALUES(m,moment,moment+interval '2 hours','VALID') RETURNING id INTO window_id;
  INSERT INTO gym.visits(member_id,occupancy_window_id,checked_in_at,attendance_date,admission_kind,membership_id,reward_eligible,status,source,recorded_by,reason) VALUES(m,window_id,moment,(moment AT TIME ZONE 'Asia/Seoul')::date,'FACILITY',pass,true,'VALID','MANUAL',__OPERATOR__,'TEST') RETURNING id INTO visit;
  INSERT INTO gym.visit_revisions(visit_id,actor_account_id,reason,before_values,after_values) VALUES(visit,__OPERATOR__,'TEST','{}','{}');
  INSERT INTO gym.checkin_requests(device_id,request_key,payload_fingerprint,qr_credential_id,result_code,visit_id,processed_at) VALUES(device,'TEST-'||m,decode(md5('request'||a),'hex'),qr,'SUCCESS',visit,now());
  INSERT INTO gym.streak_states(member_id) VALUES(m);
  INSERT INTO gym.streak_evaluations(member_id,business_date,revision,verdict,count_before,count_after,policy_version_id,evidence,operation_key) VALUES(m,(moment AT TIME ZONE 'Asia/Seoul')::date,1,'ATTEND',9,0,pol,'{}','TEST-EVALUATION-'||m) RETURNING id INTO evaluation;
  INSERT INTO gym.reward_awards(member_id,membership_id,evaluation_id,entitlement_key,status,awarded_at) VALUES(m,pass,evaluation,'TEST-AWARD-'||m,'APPLIED',now()) RETURNING id INTO award;
  INSERT INTO gym.membership_adjustments(membership_id,member_id,kind,before_starts_on,after_starts_on,before_expires_on,after_expires_on,reward_award_id,policy_version_id,operation_key,reason) VALUES(pass,m,'REWARD',current_date-30,current_date-30,current_date-2,current_date-1,award,pol,'TEST-EXTEND-'||m,'TEST');
  INSERT INTO gym.notifications(recipient_account_id,type_code,dedupe_key,body_ciphertext,key_ref,visible_at,purge_after) VALUES(a,'JOURNAL','TEST-NOTICE-'||a,decode('__BODY__','hex'),'local-dev',now(),now()+interval '1 day') RETURNING id INTO notice;
  INSERT INTO gym.push_devices(account_id,platform,token_hash,token_ciphertext,key_ref,revoked_at) VALUES(a,'ANDROID',decode(md5('push'||a),'hex'),decode('__BODY__','hex'),'local-dev',now()) RETURNING id INTO push;
  INSERT INTO gym.push_deliveries(notification_id,push_device_id,status,first_scheduled_at,next_attempt_at,stop_at) VALUES(notice,push,'PENDING',now(),now(),now()+interval '30 minutes') RETURNING id INTO delivery;
  INSERT INTO gym.notification_attempts(delivery_id,attempt_no,result) VALUES(delivery,1,'FAILED');
  INSERT INTO gym.audit_events(actor_account_id,actor_type,target_type,target_id,action,reason_code,purge_after) VALUES(a,'ACCOUNT','ACCOUNT',a::text,'WITHDRAWAL_REQUESTED','TEST',now()+interval '1 year');
 END IF;
 SELECT request_id INTO r FROM gym.enqueue_member_withdrawal(a);
 INSERT INTO fixture_result VALUES(jsonb_build_object('account',a,'member',m,'request',r));
END $fixture$;
SELECT value FROM fixture_result;
'@
    $sql=$sql.Replace('__NAME__',$name).Replace('__PHONE__',$phone).Replace('__LOOKUP__',$lookup).Replace('__BODY__',$body).Replace('__OPERATOR__',"$operatorId").Replace('__KIND__',$Kind)
    return Read-Owner $sql
}

try {
    if ($testDatabase -notmatch '^gym_test_[0-9a-f]{32}$' -or [IO.Path]::GetDirectoryName([IO.Path]::GetFullPath($runDirectory)) -ne $validationRoot) { throw 'Unexpected temporary database or path.' }
    New-Item -ItemType Directory -Path $runDirectory | Out-Null
    $env:PGPASSWORD=$admin.password
    $pgBin='C:\Program Files\PostgreSQL\15\bin'
    $arguments=@('-h',$admin.host,'-p',"$($admin.port)",'-U',$admin.user,'-w')
    & (Join-Path $pgBin 'pg_dump.exe') @arguments -d $admin.database --schema-only -f (Join-Path $runDirectory 'schema.sql')
    if ($LASTEXITCODE -ne 0) { throw 'Schema copy failed.' }
    & (Join-Path $pgBin 'createdb.exe') @arguments -T template0 $testDatabase
    if ($LASTEXITCODE -ne 0) { throw 'Temporary database creation failed.' }
    $created=$true
    $null=Owner-Sql (Get-Content -LiteralPath (Join-Path $runDirectory 'schema.sql') -Raw -Encoding utf8)
    foreach ($migration in @('015_notifications_runtime.sql','022_privacy_worker.sql')) { $null=Owner-Sql (Get-Content -LiteralPath (Join-Path $taskRoot "db/$migration") -Raw -Encoding utf8) }
    $null=Owner-Sql "GRANT CONNECT ON DATABASE $testDatabase TO gym_privacy_worker,gym_app;"
    $testOwner|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $runDirectory 'owner.json') -Encoding utf8
    $testWorker|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $runDirectory 'connection.json') -Encoding utf8
    New-Item -ItemType Directory -Path (Join-Path $runDirectory 'retention-keys') | Out-Null
    $operatorId=[long](Owner-Sql "INSERT INTO gym.accounts(phone_lookup_hmac,phone_ciphertext,display_name_ciphertext,pii_key_ref,password_hash,status) VALUES(decode(md5('TEST operator'),'hex'),decode('00','hex'),decode('00','hex'),'test','TEST-ONLY-UNUSED','ACTIVE') RETURNING id;")
    $null=Owner-Sql "INSERT INTO gym.account_roles(account_id,role,granted_by) VALUES($operatorId,'OPERATOR',$operatorId);"

    Check-Privacy 'linked history purge, isolation, replay, and backup completion gate' {
        $fixture=New-PrivacyFixture Rich
        $other=New-PrivacyFixture Empty
        Review-TestFixture $fixture
        $plan=Invoke-TestWorker $fixture
        Assert-Privacy ($plan.ready -eq $true) "Plan was not ready: $($plan.reason)"
        Assert-Privacy ((Owner-Sql "SELECT count(*) FROM gym.members WHERE id=$($fixture.member);") -eq '1') 'Read-only mode changed data.'
        $outcome=Invoke-TestWorker $fixture -Execute
        Assert-Privacy ($outcome.status -eq 'LIVE_PURGED') "Purge failed: $($outcome.status) / $($outcome.errorCode)"
        foreach($table in @('members','visits','pt_journals','pt_passes','pt_bookings','memberships','streak_evaluations','pt_credit_entries','member_qr_credentials')) {
            $column=if($table -eq 'members'){'id'}else{'member_id'}
            Assert-Privacy ((Owner-Sql "SELECT count(*) FROM gym.$table WHERE $column=$($fixture.member);") -eq '0') "Target rows remain in $table."
        }
        Assert-Privacy ((Owner-Sql "SELECT count(*) FROM gym.members WHERE id=$($other.member);") -eq '1') 'Unrelated member changed.'
        $cipher=Owner-Sql "SELECT encode(display_name_ciphertext,'hex') FROM gym.accounts WHERE id=$($fixture.account);"
        Assert-Privacy ((Open-PrivacyCipher $cipher $appKey) -eq '삭제된 회원') 'Profile was not replaced with a valid ciphertext.'
        Assert-Privacy ((Owner-Sql "SELECT status||':'||exception_reason_code FROM gym_private.deletion_requests WHERE id=$($fixture.request);") -eq 'EXCEPTION:BACKUP_AND_KEY_EVIDENCE_REQUIRED') 'Request was prematurely completed.'
        Assert-Privacy ((Owner-Sql "SELECT count(*) FROM gym_private.deletion_manifest WHERE request_id=$($fixture.request) AND (backup_purged_at IS NOT NULL OR key_destroyed_at IS NOT NULL);") -eq '0') 'Unsupported backup/key evidence was recorded.'
        $replay=Invoke-TestWorker $fixture -Execute
        Assert-Privacy ($replay.reason -eq 'LIVE_ALREADY_PURGED') 'Replay tried to purge again.'
        Assert-Privacy ((Owner-Sql "SELECT attempts FROM gym_private.member_purge_evidence WHERE request_id=$($fixture.request);") -eq '1') 'Replay increased execution count.'
    }
    Check-Privacy 'encrypted minimal retention and request-scoped key path' {
        $fixture=New-PrivacyFixture Rich
        $rule=[long](Owner-Sql "INSERT INTO gym_private.retention_rules(record_category,legal_basis,applicability_evidence_ref,duration_months,effective_from,enabled,approved_by_ref) VALUES('MEMBER_CONTRACT','TEST ONLY','TEST-EVIDENCE',12,current_date,true,'operator:$operatorId') RETURNING id;")
        Review-TestFixture $fixture $rule
        $outcome=Invoke-TestWorker $fixture -Execute
        Assert-Privacy ($outcome.status -eq 'LIVE_PURGED' -and $outcome.retained) 'Retention purge failed.'
        $record=Read-Owner "SELECT jsonb_build_object('body',encode(r.payload_ciphertext,'hex'),'key',r.key_ref,'rule',r.rule_id) FROM gym_private.retained_records r JOIN gym_private.member_purge_evidence e ON e.retained_record_id=r.id WHERE e.request_id=$($fixture.request);"
        $keyPath=Join-Path $runDirectory "retention-keys/$($fixture.request).key"
        Assert-Privacy (Test-Path -LiteralPath $keyPath) 'Isolated retention key was not written.'
        $key=[IO.File]::ReadAllBytes($keyPath)
        try { $payload=(Open-PrivacyCipher $record.body $key)|ConvertFrom-Json } finally{[Array]::Clear($key,0,$key.Length)}
        Assert-Privacy ((Open-PrivacyCipher $payload.nameCiphertext $appKey) -eq 'TEST privacy member') 'Retained identity could not be recovered.'
        Assert-Privacy ($payload.facility.Count -eq 1 -and $payload.pt.Count -eq 1 -and $payload.lessons.Count -eq 1) 'Contract snapshot was incomplete.'
        Assert-Privacy (!$payload.PSObject.Properties['password'] -and !$payload.PSObject.Properties['journal'] -and !$payload.PSObject.Properties['visits']) 'Unexpected retention fields.'
    }
    Check-Privacy 'open settlement and missing retention review block deletion' {
        $open=New-PrivacyFixture Open
        $result=Invoke-TestWorker $open -Execute
        Assert-Privacy ($result.reason -eq 'SETTLEMENT_REQUIRED') 'Open contract was not blocked.'
        $closed=New-PrivacyFixture Rich
        $result=Invoke-TestWorker $closed -Execute
        Assert-Privacy ($result.reason -eq 'RETENTION_REVIEW_REQUIRED') 'Missing review was not blocked.'
        Assert-Privacy ((Owner-Sql "SELECT count(*) FROM gym.members WHERE id IN($($open.member),$($closed.member));") -eq '2') 'Blocked request lost member data.'
    }
    Check-Privacy 'late delete failure rolls back retention and all earlier deletes' {
        $fixture=New-PrivacyFixture Rich
        $rule=[long](Owner-Sql "SELECT id FROM gym_private.retention_rules WHERE enabled ORDER BY id LIMIT 1;")
        Review-TestFixture $fixture $rule
        $null=Owner-Sql 'CREATE FUNCTION gym.privacy_test_failure() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION ''TEST forced failure''; END $$; CREATE TRIGGER privacy_test_failure BEFORE DELETE ON gym.members FOR EACH ROW EXECUTE FUNCTION gym.privacy_test_failure();'
        $failed=$false
        try { $null=Invoke-TestWorker $fixture -Execute } catch { $failed=$true }
        finally { $null=Owner-Sql 'DROP TRIGGER privacy_test_failure ON gym.members; DROP FUNCTION gym.privacy_test_failure();' }
        Assert-Privacy $failed 'Injected delete failure was not reported.'
        foreach($table in @('visits','pt_journals','pt_credit_entries')) { Assert-Privacy (([long](Owner-Sql "SELECT count(*) FROM gym.$table WHERE member_id=$($fixture.member);")) -gt 0) "Rollback did not restore $table." }
        Assert-Privacy ((Owner-Sql "SELECT count(*) FROM gym_private.retained_records WHERE subject_ref='withdrawal:$($fixture.request)';") -eq '0') 'Rolled-back retention was persisted.'
        Assert-Privacy ((Owner-Sql "SELECT service_deleted_at IS NULL FROM gym_private.member_purge_evidence WHERE request_id=$($fixture.request);") -eq 't') 'Failure left completion evidence.'
        $retry=Invoke-TestWorker $fixture -Execute
        Assert-Privacy ($retry.status -eq 'LIVE_PURGED') 'Retry did not recover.'
        Assert-Privacy ((Owner-Sql "SELECT attempts FROM gym_private.member_purge_evidence WHERE request_id=$($fixture.request);") -eq '2') 'Retry evidence was not recorded.'
    }
    Check-Privacy 'worker cannot read tables, approve reviews, or assume executor role' {
        $permissions=Worker-Sql "SELECT jsonb_build_object('private',has_schema_privilege(current_user,'gym_private','USAGE'),'review',has_function_privilege(current_user,'gym.review_member_purge(bigint,bigint,text,text,bigint,timestamptz)','EXECUTE'),'executor',pg_has_role(current_user,'gym_privacy_executor','MEMBER'),'delete',has_table_privilege(current_user,'gym.accounts','DELETE'),'appRun',has_function_privilege('gym_app','gym.run_member_purge(bigint,jsonb)','EXECUTE'),'appPurger',pg_has_role('gym_app','gym_purger','MEMBER'));" | ConvertFrom-Json
        foreach($value in $permissions.PSObject.Properties) { Assert-Privacy ($value.Value -eq $false) "Unexpected permission: $($value.Name)" }
    }
    Check-Privacy 'unknown reference schema blocks automatic deletion' {
        $fixture=New-PrivacyFixture Empty
        $null=Owner-Sql 'CREATE TABLE gym.privacy_test_reference(id bigint REFERENCES gym.accounts);'
        try { $plan=Invoke-TestWorker $fixture;Assert-Privacy ($plan.reason -eq 'SCHEMA_REVIEW_REQUIRED') 'Unknown schema was not blocked.' }
        finally { $null=Owner-Sql 'DROP TABLE gym.privacy_test_reference;' }
    }
    Write-Output "Privacy worker checks passed: $checks"
} catch {
    # [기능] 시험 DB의 오류만 진단합니다. 실제 작업자는 이 상세 내용을 출력하지 않습니다.
    if ($testDatabase -match '^gym_test_[0-9a-f]{32}$' -and $_.Exception.Data['PrivacyDbError']) { Write-Output "TEST DB error: $($_.Exception.Data['PrivacyDbError'])" }
    throw
} finally {
    try {
        $env:PGPASSWORD=$admin.password
        if ($created) { & 'C:\Program Files\PostgreSQL\15\bin\dropdb.exe' @arguments --force $testDatabase; if($LASTEXITCODE -ne 0){throw 'Temporary DB cleanup failed.'} }
        if (Test-Path -LiteralPath $runDirectory) {
            $resolved=(Resolve-Path -LiteralPath $runDirectory).Path
            if ([IO.Path]::GetDirectoryName($resolved) -ne $validationRoot -or (Split-Path $resolved -Leaf) -notmatch '^gym_test_[0-9a-f]{32}$' -or ((Get-Item -LiteralPath $resolved).Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw 'Refusing unexpected cleanup path.' }
            Remove-Item -LiteralPath $resolved -Recurse -Force
        }
    } finally { $env:PGPASSWORD=$savedPassword;[Array]::Clear($appKey,0,$appKey.Length) }
}
