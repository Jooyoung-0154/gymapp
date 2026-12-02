# 대상: verify-local-privacy-completion.ps1
# 실제 원본·빈 백업 폴더·로컬 키를 확인하고 서명된 별도 대장을 남긴 뒤 실습 범위만 완료합니다.
#Requires -Version 7.2
param([Parameter(Mandatory)][long]$RequestId,[switch]$Execute,[string]$WorkerConfig)
$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'privacy-worker-common.ps1')
. (Join-Path $PSScriptRoot 'local-privacy-proof-common.ps1')
$taskRoot=Split-Path $PSScriptRoot -Parent
if(!$WorkerConfig){$WorkerConfig=Join-Path $taskRoot '.validation/privacy-worker/connection.json'}
$stateRoot=Split-Path ([IO.Path]::GetFullPath($WorkerConfig)) -Parent
$connection=Get-Content -LiteralPath $WorkerConfig -Raw -Encoding utf8|ConvertFrom-Json
$scope=Get-Content -LiteralPath (Join-Path $stateRoot 'local-scope.json') -Raw -Encoding utf8|ConvertFrom-Json
if($RequestId -le 0 -or $connection.user -ne 'gym_privacy_worker' -or $scope.scope -ne 'LOCAL_PRACTICE_NO_BACKUPS' -or $connection.database -ne $scope.database -or $connection.host -ne $scope.host -or [int]$connection.port -ne [int]$scope.port){throw 'Worker, database, and local scope must match.'}
$scopeId=[guid]::Parse($scope.scopeId).ToString()
$lease=$null;$signKey=$null;$appKey=$null;$failureReason='VERIFICATION_FAILED'
try{
    Assert-LocalProofDirectory $stateRoot
    $lockPath=Join-Path $stateRoot 'local-proof.lock';Assert-LocalProofFile $lockPath $stateRoot
    $lease=[IO.File]::Open($lockPath,[IO.FileMode]::OpenOrCreate,[IO.FileAccess]::ReadWrite,[IO.FileShare]::None)
    $registered=Invoke-PrivacySql $connection "SELECT gym.local_privacy_scope_state('$scopeId'::uuid);"|ConvertFrom-Json
    if(!$registered -or !$registered.noExternalBackupsDeclared -or $registered.rootFingerprint -ne $scope.rootFingerprint){$failureReason='SCOPE_MISMATCH';throw 'Local scope is not registered for this database.'}
    $backupRoot=Join-Path $stateRoot 'local-backups';$ledgerRoot=Join-Path $stateRoot 'local-proof-ledger';$signRoot=Join-Path $stateRoot 'local-proof-keys'
    foreach($directory in @($backupRoot,$ledgerRoot,$signRoot)){Assert-LocalProofDirectory $directory}
    $rootHash=Get-LocalProofHash ([Text.Encoding]::UTF8.GetBytes([IO.Path]::GetFullPath($backupRoot).ToLowerInvariant()))
    if($rootHash -ne $scope.rootFingerprint){$failureReason='SCOPE_MISMATCH';throw 'Backup root changed.'}
    $markerPath=Join-Path $backupRoot '.scope.json';Assert-LocalProofFile $markerPath $backupRoot
    if((Get-Content -LiteralPath $markerPath -Raw -Encoding utf8|ConvertFrom-Json).scopeId -ne $scopeId){$failureReason='SCOPE_MISMATCH';throw 'Backup marker does not match.'}
    $unknown=@(Get-ChildItem -LiteralPath $backupRoot -Force|Where-Object{$_.Name -ne '.scope.json'})
    if($unknown.Count){$failureReason='UNKNOWN_BACKUP_FILES';throw 'Backup files or directories exist. This empty-backup practice scope cannot mark them as purged.'}
    if($registered.invalidReason -eq 'UNKNOWN_BACKUP_FILES'){$failureReason='UNKNOWN_BACKUP_FILES';throw 'Backup scope needs a fresh administrator no-external-backup declaration.'}
    $signPath=Join-Path $signRoot 'signing.key';Assert-LocalProofFile $signPath $signRoot
    $signKey=[IO.File]::ReadAllBytes($signPath)
    if($signKey.Length -ne 32 -or (Get-LocalProofHash $signKey) -ne $scope.signingKeyFingerprint){$failureReason='LEDGER_CHECK_FAILED';throw 'Local ledger signing key changed.'}
    # [처리 흐름] 서명 대장이 손상돼 있으면 새 증거를 덧붙여 덮지 않고 확인을 중단합니다.
    $ledgerHashes=[Collections.Generic.HashSet[string]]::new()
    foreach($file in Get-ChildItem -LiteralPath $ledgerRoot -Force){
        Assert-LocalProofFile $file.FullName $ledgerRoot
        if($file.Extension -ne '.json'){$failureReason='LEDGER_CHECK_FAILED';throw 'Unknown ledger file.'}
        $null=Read-LocalPrivacyReceipt $file.FullName $signKey
        $null=$ledgerHashes.Add((Get-LocalProofHash ([IO.File]::ReadAllBytes($file.FullName))))
    }
    foreach($digest in $registered.expectedLedgerDigests){if(!$ledgerHashes.Contains($digest)){$failureReason='LEDGER_CHECK_FAILED';throw 'A recorded independent receipt is missing or changed.'}}
    $subject=Invoke-PrivacySql $connection "SELECT gym.local_privacy_subject($RequestId);"|ConvertFrom-Json
    if(!$subject.ready){$failureReason='LIVE_EVIDENCE_REQUIRED';throw 'Live purge and source state verification are required first.'}
    $secrets=Get-Content -LiteralPath (Join-Path $taskRoot '.validation/app/secrets.json') -Raw -Encoding utf8|ConvertFrom-Json
    $appKey=[Convert]::FromBase64String($secrets.encryptionKey)
    if((Unprotect-LocalPrivacyText $subject.nameCiphertext $appKey) -ne '삭제된 회원' -or (Unprotect-LocalPrivacyText $subject.phoneCiphertext $appKey) -ne ''){$failureReason='LIVE_EVIDENCE_REQUIRED';throw 'Original profile was not cleared.'}
    $keyRoot=Join-Path $stateRoot 'retention-keys';Assert-LocalProofDirectory $keyRoot
    $retentionKeyPath=Join-Path $keyRoot "$RequestId.key";Assert-LocalProofFile $retentionKeyPath $keyRoot
    $keyState='NONE';$wouldRemoveKey=$false
    if($null -eq $subject.retention){
        if(Test-Path -LiteralPath $retentionKeyPath){$failureReason='KEY_CHECK_FAILED';throw 'Unregistered retained key needs review.'}
    }elseif($subject.retention.status -eq 'RETAINED' -and !$subject.retention.expired){
        if($subject.retention.keyRef -ne "local-retention:$RequestId"){$failureReason='KEY_CHECK_FAILED';throw 'External retention keys are outside this local scope.'}
        $key=[IO.File]::ReadAllBytes($retentionKeyPath)
        try{if($key.Length -ne 32){throw 'Invalid retained key.'};$null=Unprotect-LocalPrivacyText $subject.retention.ciphertext $key}finally{[Array]::Clear($key,0,$key.Length)}
        $keyState='RETAINED_VALID'
    }else{
        if(!$subject.retention.expired){$failureReason='KEY_CHECK_FAILED';throw 'Unexpected retained record state needs review.'}
        $keyState='EXPIRED_REMOVED';$wouldRemoveKey=Test-Path -LiteralPath $retentionKeyPath
        $intentPath=Join-Path $ledgerRoot "$RequestId.retention-key-removal.json"
        if($subject.retention.status -eq 'RETAINED'){
            if($subject.retention.keyRef -ne "local-retention:$RequestId"){$failureReason='KEY_CHECK_FAILED';throw 'External key cannot be removed.'}
            $payloadHash=Get-LocalProofHash ([Convert]::FromHexString($subject.retention.ciphertext))
            if($wouldRemoveKey){
                $key=[IO.File]::ReadAllBytes($retentionKeyPath)
                try{$keyHash=Get-LocalProofHash $key;$null=Unprotect-LocalPrivacyText $subject.retention.ciphertext $key}finally{[Array]::Clear($key,0,$key.Length)}
                if($Execute){
                    if(Test-Path -LiteralPath $intentPath){
                        $intent=Read-LocalPrivacyReceipt $intentPath $signKey
                        if($intent.keyFingerprint -ne $keyHash -or $intent.payloadFingerprint -ne $payloadHash -or $intent.scopeId -ne $scopeId -or $intent.requestId -ne $RequestId){throw 'Key removal intent mismatch.'}
                    }else{
                        $null=Write-LocalPrivacyReceipt $intentPath ([ordered]@{scopeId=$scopeId;requestId=$RequestId;phase='EXPIRED_KEY_REMOVAL_INTENT';keyFingerprint=$keyHash;payloadFingerprint=$payloadHash;at=[DateTimeOffset]::UtcNow.ToString('o')}) $signKey
                    }
                    # [기능] 제거 대상은 만료된 이 접수의 키 파일 하나뿐입니다. 공통 앱 키·서명 키는 제거하지 않습니다.
                    [IO.File]::Delete($retentionKeyPath)
                }
            }else{
                if(!(Test-Path -LiteralPath $intentPath)){$failureReason='KEY_CHECK_FAILED';throw 'Missing key has no signed removal intent.'}
                $intent=Read-LocalPrivacyReceipt $intentPath $signKey
                if($intent.scopeId -ne $scopeId -or $intent.requestId -ne $RequestId -or $intent.payloadFingerprint -ne $payloadHash){throw 'Cannot resume unverified key removal.'}
            }
        }elseif($wouldRemoveKey){$failureReason='KEY_CHECK_FAILED';throw 'Destroyed retention record still has a local key file.'}
        if($Execute -and (Test-Path -LiteralPath $retentionKeyPath)){throw 'Expired key file remains.'}
    }
    if(!$Execute){[ordered]@{requestId=$RequestId;status='READY_TO_VERIFY';scope=$scope.scope;backupInventory='EMPTY_VERIFIED';retentionKeyState=$keyState;wouldRemoveExpiredKey=$wouldRemoveKey}|ConvertTo-Json -Compress;return}
    $inventoryHash=Get-LocalProofHash ([Text.Encoding]::UTF8.GetBytes("$scopeId|$rootHash|EMPTY|"+(Get-LocalProofHash ([IO.File]::ReadAllBytes($markerPath)))))
    $receiptPath=Join-Path $ledgerRoot "$RequestId.$([guid]::NewGuid().ToString('N')).json"
    $payload=[ordered]@{requestId=$RequestId;scopeId=$scopeId;scope=$scope.scope;database=$connection.database;rootFingerprint=$rootHash;profileFingerprint=$subject.profileFingerprint;inventoryFingerprint=$inventoryHash;inventoryState='EMPTY_VERIFIED';sharedKeyAction='RETAINED_FOR_OTHER_MEMBERS';retentionKeyState=$keyState;checkedAt=[DateTimeOffset]::UtcNow.ToString('o')}
    $digest=Write-LocalPrivacyReceipt $receiptPath $payload $signKey
    $null=Read-LocalPrivacyReceipt $receiptPath $signKey
    $payload.ledgerDigest=$digest
    $body=ConvertTo-PrivacySqlText ($payload|ConvertTo-Json -Depth 5 -Compress)
    if(@(Get-ChildItem -LiteralPath $backupRoot -Force|Where-Object{$_.Name -ne '.scope.json'}).Count){$failureReason='UNKNOWN_BACKUP_FILES';throw 'Backup inventory changed during verification.'}
    $result=Invoke-PrivacySql $connection "SELECT gym.finalize_local_privacy($RequestId,'$scopeId'::uuid,${body}::jsonb);"|ConvertFrom-Json
    $result|ConvertTo-Json -Compress
}catch{
    if($Execute){try{$reason=ConvertTo-PrivacySqlText $failureReason;$null=Invoke-PrivacySql $connection "SELECT gym.local_privacy_scope_invalid('$scopeId'::uuid,$reason);"}catch{}}
    throw
}finally{
    if($lease){$lease.Dispose()}
    if($signKey){[Array]::Clear($signKey,0,$signKey.Length)}
    if($appKey){[Array]::Clear($appKey,0,$appKey.Length)}
}
