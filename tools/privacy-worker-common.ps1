# 대상: privacy-worker-common.ps1
# 개인정보 작업 명령의 DB 연결과 AES-GCM 처리를 공유합니다. 비밀값·원문은 출력하지 않습니다.
#Requires -Version 7.2
function ConvertTo-PrivacySqlText([string]$Value) {
    $hex = [Convert]::ToHexString([Text.Encoding]::UTF8.GetBytes($Value)).ToLowerInvariant()
    return "convert_from(decode('$hex','hex'),'UTF8')"
}
function Invoke-PrivacySql($Connection, [string]$Sql) {
    $savedPassword = $env:PGPASSWORD
    try {
        $env:PGPASSWORD = $Connection.password
        $result = @($Sql | & 'C:\Program Files\PostgreSQL\15\bin\psql.exe' -X -w -h $Connection.host -p $Connection.port -U $Connection.user -d $Connection.database -v ON_ERROR_STOP=1 -v VERBOSITY=terse -q -A -t 2>&1)
        if ($LASTEXITCODE -ne 0) {
            $failure = [InvalidOperationException]::new('Privacy DB command failed. Check connection, migration, and role configuration.')
            $failure.Data['PrivacyDbError'] = ($result -join "`n")
            throw $failure
        }
        return ($result -join "`n").Trim()
    } finally { $env:PGPASSWORD = $savedPassword }
}
function Protect-PrivacyText([string]$Value, [byte[]]$Key) {
    $plain = [Text.Encoding]::UTF8.GetBytes($Value)
    $nonce = [Security.Cryptography.RandomNumberGenerator]::GetBytes(12)
    $cipher = [byte[]]::new($plain.Length)
    $tag = [byte[]]::new(16)
    $aes = [Security.Cryptography.AesGcm]::new($Key)
    try { $aes.Encrypt($nonce,$plain,$cipher,$tag) } finally { $aes.Dispose(); [Array]::Clear($plain,0,$plain.Length) }
    $result = [byte[]]::new(28+$cipher.Length)
    [Array]::Copy($nonce,0,$result,0,12)
    [Array]::Copy($cipher,0,$result,12,$cipher.Length)
    [Array]::Copy($tag,0,$result,12+$cipher.Length,16)
    return [Convert]::ToHexString($result).ToLowerInvariant()
}
