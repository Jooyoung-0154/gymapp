# [목적] 임시 DB·가상 회원·임시 파일만으로 로컬 완료 판정과 실패 차단을 검증합니다.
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

function Verify-Test($Fixture,[switch]$Execute) {
    $output=& (Join-Path $PSScriptRoot 'verify-local-privacy-completion.ps1') -WorkerConfig (Join-Path $runDirectory 'connection.json') -RequestId $Fixture.request -Execute:$Execute
    return ($output -join "`n")|ConvertFrom-Json
}
function Reset-TestScope {
    & (Join-Path $PSScriptRoot 'prepare-local-privacy-scope.ps1') -NoExternalBackups -StateDirectory $runDirectory -OwnerConfig (Join-Path $runDirectory 'owner.json')|Out-Null
}
function Status-Test($Fixture) {
    $result=Read-Owner "SELECT gym.admin_deletion_status($operatorId,9223372036854775807,false,$($Fixture.request));"
    return $result.items[0]
}
function Reject-Test([scriptblock]$Action,[string]$Message) {
    $rejected=$false;try{& $Action|Out-Null}catch{$rejected=$true}
    Assert-Privacy $rejected $Message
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
    foreach ($migration in @('015_notifications_runtime.sql','022_privacy_worker.sql','024_local_privacy_completion.sql','023_admin_deletion_status.sql')) { $null=Owner-Sql (Get-Content -LiteralPath (Join-Path $taskRoot "db/$migration") -Raw -Encoding utf8) }
    $null=Owner-Sql "GRANT CONNECT ON DATABASE $testDatabase TO gym_privacy_worker,gym_app;"
    $testOwner|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $runDirectory 'owner.json') -Encoding utf8
    $testWorker|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $runDirectory 'connection.json') -Encoding utf8
    New-Item -ItemType Directory -Path (Join-Path $runDirectory 'retention-keys') | Out-Null
    $operatorId=[long](Owner-Sql "INSERT INTO gym.accounts(phone_lookup_hmac,phone_ciphertext,display_name_ciphertext,pii_key_ref,password_hash,status) VALUES(decode(md5('TEST operator'),'hex'),decode('00','hex'),decode('00','hex'),'test','TEST-ONLY-UNUSED','ACTIVE') RETURNING id;")
    $null=Owner-Sql "INSERT INTO gym.account_roles(account_id,role,granted_by) VALUES($operatorId,'OPERATOR',$operatorId);"


    Reset-TestScope
    $backupPath=Join-Path $runDirectory 'local-backups/unexpected.dump'
    $ledgerRoot=Join-Path $runDirectory 'local-proof-ledger'
    Check-Privacy 'dry run leaves request, ledger, and keys unchanged; actual empty scope completes' {
        $script:empty=New-PrivacyFixture Empty
        $null=Invoke-TestWorker $empty -Execute
        $before=Owner-Sql "SELECT status FROM gym_private.deletion_requests WHERE id=$($empty.request);"
        $result=Verify-Test $empty
        Assert-Privacy ($result.status -eq 'READY_TO_VERIFY') 'Dry run did not check evidence.'
        Assert-Privacy ((Owner-Sql "SELECT status FROM gym_private.deletion_requests WHERE id=$($empty.request);") -eq $before) 'Dry run changed request.'
        Assert-Privacy (@(Get-ChildItem -LiteralPath $ledgerRoot -Force).Count -eq 0) 'Dry run wrote receipt.'
        $result=Verify-Test $empty -Execute
        Assert-Privacy ($result.status -eq 'COMPLETED' -and $result.scope -eq 'LOCAL_PRACTICE_NO_BACKUPS') 'Local completion failed.'
        $status=Status-Test $empty
        Assert-Privacy ($status.stage -eq 'COMPLETED' -and $status.completionScope -eq 'LOCAL_PRACTICE_NO_BACKUPS' -and $status.localVerifiedAt -and $status.responsible -eq 'LOCAL') 'Admin local scope projection failed.'
        Assert-Privacy (@($status.resources|Where-Object{!$_.backupDone}).Count -eq 0) 'Verified empty inventory was not shown.'
        Assert-Privacy ((Owner-Sql "SELECT count(*) FROM gym_private.deletion_manifest WHERE request_id=$($empty.request) AND (backup_purged_at IS NOT NULL OR key_destroyed_at IS NOT NULL);") -eq '0') 'Invented backup/key destruction timestamps.'
    }
    Check-Privacy 'backup discovery invalidates completion until declaration and re-verification' {
        [IO.File]::WriteAllText($backupPath,'TEST ONLY - NOT A BACKUP')
        Reject-Test {Verify-Test $empty -Execute} 'Unknown backup file was accepted.'
        Assert-Privacy ((Status-Test $empty).stage -eq 'VERIFY_REQUIRED') 'Discovered backup did not invalidate completion.'
        [IO.File]::Delete($backupPath)
        Reject-Test {Verify-Test $empty -Execute} 'Removing file alone reset declaration.'
        Reset-TestScope
        $null=Verify-Test $empty -Execute
        Assert-Privacy ((Status-Test $empty).stage -eq 'COMPLETED') 'Fresh verification did not recover.'
    }
    Check-Privacy 'receipt tampering and missing recorded receipt block completion' {
        $receipt=Get-ChildItem -LiteralPath $ledgerRoot -File|Select-Object -First 1
        $original=[IO.File]::ReadAllBytes($receipt.FullName)
        try {
            [IO.File]::WriteAllText($receipt.FullName,'{"payload":"AA==","signature":"AA=="}')
            Reject-Test {Verify-Test $empty -Execute} 'Tampered signature accepted.'
            Assert-Privacy ((Status-Test $empty).stage -eq 'VERIFY_REQUIRED') 'Tampered ledger left completed status.'
        }finally{[IO.File]::WriteAllBytes($receipt.FullName,$original)}
        $null=Verify-Test $empty -Execute
        $digest=Owner-Sql "SELECT ledger_digest FROM gym_private.local_privacy_completion WHERE request_id=$($empty.request);"
        $receipt=Get-ChildItem -LiteralPath $ledgerRoot -File|Where-Object{(Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant() -eq $digest}|Select-Object -First 1
        $original=[IO.File]::ReadAllBytes($receipt.FullName)
        try{[IO.File]::Delete($receipt.FullName);Reject-Test {Verify-Test $empty -Execute} 'Missing recorded receipt accepted.'}
        finally{[IO.File]::WriteAllBytes($receipt.FullName,$original)}
        $null=Verify-Test $empty -Execute
    }
    Check-Privacy 'unexpired contract key remains readable; expiry downgrades admin completion' {
        $script:retained=New-PrivacyFixture Rich
        $rule=[long](Owner-Sql "INSERT INTO gym_private.retention_rules(record_category,legal_basis,applicability_evidence_ref,duration_months,effective_from,enabled,approved_by_ref) VALUES('MEMBER_CONTRACT','TEST ONLY','TEST-EVIDENCE',12,current_date,true,'operator:$operatorId') RETURNING id;")
        Review-TestFixture $retained $rule
        $null=Invoke-TestWorker $retained -Execute
        $script:keyPath=Join-Path $runDirectory "retention-keys/$($retained.request).key"
        $keyHash=(Get-FileHash -LiteralPath $keyPath).Hash
        $result=Verify-Test $retained -Execute
        Assert-Privacy ($result.retentionKeyState -eq 'RETAINED_VALID') 'Valid key was not retained.'
        Assert-Privacy ((Get-FileHash -LiteralPath $keyPath).Hash -eq $keyHash) 'Valid key was changed.'
        Assert-Privacy ((Status-Test $retained).retention.status -eq 'RETAINED') 'Admin lost retention status.'
        $null=Owner-Sql "UPDATE gym_private.retained_records SET retention_starts_at=now()-interval '3 days',retain_until=now()-interval '1 day' WHERE subject_ref='withdrawal:$($retained.request)';"
        Assert-Privacy ((Status-Test $retained).stage -eq 'VERIFY_REQUIRED') 'Expired key remained completed.'
        $preview=Verify-Test $retained
        Assert-Privacy ($preview.wouldRemoveExpiredKey -and (Test-Path -LiteralPath $keyPath)) 'Dry run removed expired key.'
    }
    Check-Privacy 'expired key removal resumes safely after database failure' {
        $null=Owner-Sql 'CREATE FUNCTION gym.local_test_failure() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION ''TEST forced finalize failure''; END $$; CREATE TRIGGER local_test_failure BEFORE UPDATE ON gym_private.retained_records FOR EACH ROW EXECUTE FUNCTION gym.local_test_failure();'
        try{Reject-Test {Verify-Test $retained -Execute} 'Injected database failure was ignored.'}
        finally{$null=Owner-Sql 'DROP TRIGGER local_test_failure ON gym_private.retained_records; DROP FUNCTION gym.local_test_failure();'}
        Assert-Privacy (!(Test-Path -LiteralPath $keyPath)) 'Expired key remained after removal step.'
        Assert-Privacy (Test-Path -LiteralPath (Join-Path $ledgerRoot "$($retained.request).retention-key-removal.json")) 'Removal intent missing.'
        Assert-Privacy ((Status-Test $retained).stage -eq 'VERIFY_REQUIRED') 'Failed finalize appeared completed.'
        $null=Verify-Test $empty -Execute
        Assert-Privacy ((Status-Test $retained).stage -eq 'VERIFY_REQUIRED') 'Another successful request restored invalid evidence.'
        $result=Verify-Test $retained -Execute
        Assert-Privacy ($result.retentionKeyState -eq 'EXPIRED_REMOVED') 'Removal retry failed.'
        Assert-Privacy ((Owner-Sql "SELECT count(*) FROM gym_private.retained_records WHERE subject_ref='withdrawal:$($retained.request)' AND status='DESTROYED' AND key_ref IS NULL AND payload_ciphertext IS NULL AND destroyed_at IS NOT NULL;") -eq '1') 'Expired payload was not cleared.'
        Assert-Privacy ((Status-Test $retained).stage -eq 'COMPLETED') 'Retried request did not complete.'
    }
    Check-Privacy 'changed source profile blocks completion and does not affect unrelated requests' {
        $null=Owner-Sql "UPDATE gym.accounts SET password_hash='TEST ONLY CHANGED' WHERE id=$($empty.account);"
        Assert-Privacy ((Status-Test $empty).stage -eq 'VERIFY_REQUIRED') 'Changed source account remained completed.'
        Reject-Test {Verify-Test $empty -Execute} 'Changed source account passed verification.'
        $null=Owner-Sql "UPDATE gym.accounts SET password_hash=NULL WHERE id=$($empty.account);"
        $null=Verify-Test $retained -Execute
        Assert-Privacy ((Status-Test $empty).stage -eq 'VERIFY_REQUIRED') 'Unverified request was restored by another request.'
        $null=Verify-Test $empty -Execute
    }
    Check-Privacy 'application has no private completion or subject access; private data absent from admin JSON' {
        $permissions=Read-Owner "SELECT jsonb_build_object('finalize',has_function_privilege('gym_app','gym.finalize_local_privacy(bigint,uuid,jsonb)','EXECUTE'),'subject',has_function_privilege('gym_app','gym.local_privacy_subject(bigint)','EXECUTE'),'private',has_schema_privilege('gym_app','gym_private','USAGE'),'workerTable',has_table_privilege('gym_privacy_worker','gym_private.local_privacy_completion','UPDATE'));"
        foreach($property in $permissions.PSObject.Properties){Assert-Privacy (!$property.Value) "Unexpected permission: $($property.Name)"}
        $json=(Status-Test $empty)|ConvertTo-Json -Depth 10
        Assert-Privacy ($json -notmatch 'nameCiphertext|phoneCiphertext|profileFingerprint|keyRef|ledgerDigest|01000000000') 'Admin JSON exposed private evidence.'
        $summary=Read-Owner "SELECT gym.admin_deletion_status($operatorId,9223372036854775807,false,NULL);"
        Assert-Privacy ($summary.summary.completed -eq 2 -and $summary.summary.pending -eq 0) 'Admin local completion totals incorrect.'
    }
    Write-Output "Local privacy completion checks passed: $checks"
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
