# 대상: prepare-privacy-worker.ps1
# 웹 서버와 분리된 작업자 계정·함수·로컬 비밀 설정만 준비합니다. 파기 작업은 실행하지 않습니다.
#Requires -Version 7.2
param([string]$OwnerConfig)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'privacy-worker-common.ps1')
$taskRoot = Split-Path $PSScriptRoot -Parent
if (!$OwnerConfig) { $OwnerConfig = Join-Path $taskRoot '.validation/dev-postgres/connection.json' }
$owner = Get-Content -LiteralPath $OwnerConfig -Raw -Encoding utf8 | ConvertFrom-Json
$localRoot = Join-Path $taskRoot '.validation/privacy-worker'
New-Item -ItemType Directory -Path $localRoot -Force | Out-Null
# [처리 흐름] 새 작업자 비밀 파일은 현재 Windows 사용자와 SYSTEM만 접근하게 합니다.
$identity = [Security.Principal.WindowsIdentity]::GetCurrent().Name
& icacls.exe $localRoot /inheritance:r /grant:r "${identity}:(OI)(CI)F" 'SYSTEM:(OI)(CI)F' *> $null
if ($LASTEXITCODE -ne 0) { throw 'Could not protect the privacy worker directory.' }
$configPath = Join-Path $localRoot 'connection.json'
if (Test-Path -LiteralPath $configPath) {
    $worker = Get-Content -LiteralPath $configPath -Raw -Encoding utf8 | ConvertFrom-Json
    if ($worker.user -ne 'gym_privacy_worker' -or $worker.database -ne $owner.database -or $worker.host -ne $owner.host -or [int]$worker.port -ne [int]$owner.port -or $worker.password -notmatch '^[0-9a-f]{64}$') { throw 'Existing worker configuration does not match the target database.' }
} else {
    $worker = [ordered]@{host=$owner.host;port=$owner.port;database=$owner.database;user='gym_privacy_worker';password=[Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)).ToLowerInvariant()}
}
foreach ($name in @('022_privacy_worker.sql','024_local_privacy_completion.sql','023_admin_deletion_status.sql')) {
    $null = Invoke-PrivacySql $owner (Get-Content -LiteralPath (Join-Path $taskRoot "db/$name") -Raw -Encoding utf8)
}
if ($owner.database -notmatch '^[a-zA-Z_][a-zA-Z0-9_]*$') { throw 'Unexpected database identifier.' }
# [정의] 작업자 로그인에는 테이블 직접 삭제·파기 그룹 소속을 주지 않고 함수 실행만 허용합니다.
$sql = "ALTER ROLE gym_privacy_worker LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOREPLICATION NOBYPASSRLS PASSWORD '$($worker.password)'; GRANT CONNECT ON DATABASE $($owner.database) TO gym_privacy_worker;"
$null = Invoke-PrivacySql $owner $sql
$worker | ConvertTo-Json | Set-Content -LiteralPath $configPath -Encoding utf8
New-Item -ItemType Directory -Path (Join-Path $localRoot 'retention-keys') -Force | Out-Null
Write-Output 'Privacy worker configuration prepared. No member data was purged.'
