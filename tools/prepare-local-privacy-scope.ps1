# 대상: prepare-local-privacy-scope.ps1
# 별도 백업 없음이 확인된 로컬 실습 범위를 등록합니다. 백업·회원 자료를 삭제하지 않습니다.
#Requires -Version 7.2
param([Parameter(Mandatory)][switch]$NoExternalBackups,[string]$StateDirectory,[string]$OwnerConfig)
$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'privacy-worker-common.ps1')
. (Join-Path $PSScriptRoot 'local-privacy-proof-common.ps1')
if(!$NoExternalBackups){throw 'Explicit local no-external-backup declaration is required.'}
$taskRoot=Split-Path $PSScriptRoot -Parent
if(!$StateDirectory){$StateDirectory=Join-Path $taskRoot '.validation/privacy-worker'}
if(!$OwnerConfig){$OwnerConfig=Join-Path $taskRoot '.validation/dev-postgres/connection.json'}
Assert-LocalProofDirectory $StateDirectory
$owner=Get-Content -LiteralPath $OwnerConfig -Raw -Encoding utf8|ConvertFrom-Json
foreach($migration in @('024_local_privacy_completion.sql','023_admin_deletion_status.sql')){
    $null=Invoke-PrivacySql $owner (Get-Content -LiteralPath (Join-Path $taskRoot "db/$migration") -Raw -Encoding utf8)
}
$identity=[Security.Principal.WindowsIdentity]::GetCurrent().Name
& icacls.exe $StateDirectory /inheritance:r /grant:r "${identity}:(OI)(CI)F" 'SYSTEM:(OI)(CI)F' *> $null
if($LASTEXITCODE -ne 0){throw 'Could not protect the local proof directory.'}
foreach($directory in @('local-backups','local-proof-keys','local-proof-ledger')){
    $path=Join-Path $StateDirectory $directory
    New-Item -ItemType Directory -Path $path -Force|Out-Null;Assert-LocalProofDirectory $path
}
$configPath=Join-Path $StateDirectory 'local-scope.json'
Assert-LocalProofFile $configPath $StateDirectory
$backupRoot=[IO.Path]::GetFullPath((Join-Path $StateDirectory 'local-backups'))
$fingerprint=Get-LocalProofHash ([Text.Encoding]::UTF8.GetBytes($backupRoot.ToLowerInvariant()))
$keyPath=Join-Path $StateDirectory 'local-proof-keys/signing.key'
if(Test-Path -LiteralPath $configPath){
    $config=Get-Content -LiteralPath $configPath -Raw -Encoding utf8|ConvertFrom-Json
    if($config.database -ne $owner.database -or $config.host -ne $owner.host -or [int]$config.port -ne [int]$owner.port -or $config.rootFingerprint -ne $fingerprint -or !(Test-Path -LiteralPath $keyPath)){throw 'Existing local scope or signing key does not match.'}
}else{
    if(Test-Path -LiteralPath $keyPath){throw 'Review the existing signing key before creating a new scope.'}
    $bytes=[Security.Cryptography.RandomNumberGenerator]::GetBytes(32)
    try{[IO.File]::WriteAllBytes($keyPath,$bytes);$keyFingerprint=Get-LocalProofHash $bytes}finally{[Array]::Clear($bytes,0,$bytes.Length)}
    $config=[ordered]@{scopeId=[guid]::NewGuid().ToString();database=$owner.database;host=$owner.host;port=$owner.port;rootFingerprint=$fingerprint;signingKeyFingerprint=$keyFingerprint;scope='LOCAL_PRACTICE_NO_BACKUPS'}
}
$scope=[guid]::Parse($config.scopeId).ToString()
$rootSql=ConvertTo-PrivacySqlText $fingerprint
$null=Invoke-PrivacySql $owner "INSERT INTO gym_private.local_backup_scopes(id,source_database,root_fingerprint,external_none_declared_at) VALUES('$scope',current_database(),$rootSql,now()) ON CONFLICT(id) DO UPDATE SET external_none_declared_at=now(),valid=false,invalid_reason=NULL WHERE local_backup_scopes.source_database=current_database() AND local_backup_scopes.root_fingerprint=EXCLUDED.root_fingerprint;"
$null=Invoke-PrivacySql $owner "UPDATE gym_private.local_privacy_completion SET valid=false WHERE scope_id='$scope'::uuid;"
$markerPath=Join-Path $backupRoot '.scope.json'
Assert-LocalProofFile $markerPath $backupRoot
if(Test-Path -LiteralPath $markerPath){
    if((Get-Content -LiteralPath $markerPath -Raw|ConvertFrom-Json).scopeId -ne $scope){throw 'Backup folder belongs to a different scope.'}
}else{@{scopeId=$scope;mode='NO_BACKUPS'}|ConvertTo-Json|Set-Content -LiteralPath $markerPath -Encoding utf8}
$config|ConvertTo-Json|Set-Content -LiteralPath $configPath -Encoding utf8
Write-Output 'Local practice scope prepared. No backup, key, or member data was deleted.'
