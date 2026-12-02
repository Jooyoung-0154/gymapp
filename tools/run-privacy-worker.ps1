# 대상: run-privacy-worker.ps1
# 별도 DB 계정으로 탈퇴 한 건의 실제 원본 자료 파기를 실행합니다. 기본 동작은 대상 조회뿐입니다.
#Requires -Version 7.2
param([long]$RequestId=0,[switch]$Execute,[string]$WorkerConfig)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'privacy-worker-common.ps1')
$taskRoot = Split-Path $PSScriptRoot -Parent
$localRoot = if ($WorkerConfig) { Split-Path ([IO.Path]::GetFullPath($WorkerConfig)) -Parent } else { Join-Path $taskRoot '.validation/privacy-worker' }
if (!$WorkerConfig) { $WorkerConfig = Join-Path $localRoot 'connection.json' }
$connection = Get-Content -LiteralPath $WorkerConfig -Raw -Encoding utf8 | ConvertFrom-Json
if ($connection.user -ne 'gym_privacy_worker') { throw 'Use the dedicated privacy worker account.' }
if ($RequestId -lt 0 -or ($Execute -and $RequestId -eq 0)) { throw 'Execution requires one positive RequestId.' }
$sql = if ($RequestId -gt 0) { "SELECT gym.member_purge_plan($RequestId);" } else { 'SELECT gym.member_purge_pending(20);' }
$plans = @(Invoke-PrivacySql $connection $sql | ConvertFrom-Json)
foreach ($plan in $plans) {
    # [처리 흐름] 원문·암호문·계약 스냅샷·키는 콘솔이나 로그에 출력하지 않습니다.
    if (!$Execute) { [ordered]@{requestId=$plan.requestId;ready=$plan.ready;reason=$plan.reason;retentionRequired=$plan.retain} | ConvertTo-Json -Compress; continue }
    $options = @{}
    if ($plan.ready) {
        $secrets = Get-Content -LiteralPath (Join-Path $taskRoot '.validation/app/secrets.json') -Raw -Encoding utf8 | ConvertFrom-Json
        $appKey = [Convert]::FromBase64String($secrets.encryptionKey)
        try {
            $options.anonymousName = Protect-PrivacyText '삭제된 회원' $appKey
            $options.emptyPhone = Protect-PrivacyText '' $appKey
        } finally { [Array]::Clear($appKey,0,$appKey.Length) }
        $options.lookup = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)).ToLowerInvariant()
        if ($plan.retain) {
            $keysRoot = Join-Path $localRoot 'retention-keys'
            if (!(Test-Path -LiteralPath $keysRoot)) { throw 'Prepare the protected retention key directory first.' }
            $keyPath = Join-Path $keysRoot "$RequestId.key"
            if (!(Test-Path -LiteralPath $keyPath)) {
                $newKey = [Security.Cryptography.RandomNumberGenerator]::GetBytes(32)
                $stream = [IO.File]::Open($keyPath,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
                try { $stream.Write($newKey);$stream.Flush($true) } finally { $stream.Dispose();[Array]::Clear($newKey,0,$newKey.Length) }
            }
            $retentionKey = [IO.File]::ReadAllBytes($keyPath)
            try {
                if ($retentionKey.Length -ne 32) { throw 'Invalid retention key file.' }
                $snapshot = $plan.snapshot | ConvertTo-Json -Depth 40 -Compress
                $options.retentionCiphertext = Protect-PrivacyText $snapshot $retentionKey
                $options.retentionKeyRef = "local-retention:$RequestId"
                $options.snapshotVersion = $plan.snapshotVersion
            } finally { [Array]::Clear($retentionKey,0,$retentionKey.Length);$snapshot=$null }
        }
    }
    $body = ConvertTo-PrivacySqlText ($options | ConvertTo-Json -Depth 5 -Compress)
    $outcome = Invoke-PrivacySql $connection "SELECT gym.run_member_purge($RequestId,${body}::jsonb);" | ConvertFrom-Json
    $outcome | Select-Object requestId,status,ready,reason,errorCode,overallComplete,retained,counts | ConvertTo-Json -Depth 4 -Compress
    if ($outcome.status -eq 'FAILED') { throw "Privacy request $RequestId failed ($($outcome.errorCode)). Changes were rolled back." }
}
