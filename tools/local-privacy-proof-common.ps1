# 대상: local-privacy-proof-common.ps1
# 로컬 실습 확인 대장의 파일 서명·경로 검사를 공유합니다.
#Requires -Version 7.2
function Get-LocalProofHash([byte[]]$Bytes) { return [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($Bytes)).ToLowerInvariant() }
function Assert-LocalProofDirectory([string]$Path) {
    $item=Get-Item -LiteralPath $Path
    if (!$item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw 'Use a normal protected local directory.' }
}
function Assert-LocalProofFile([string]$Path,[string]$Parent) {
    if ([IO.Path]::GetDirectoryName([IO.Path]::GetFullPath($Path)) -ne [IO.Path]::GetFullPath($Parent)) { throw 'File is outside its configured directory.' }
    if (Test-Path -LiteralPath $Path) {
        $item=Get-Item -LiteralPath $Path
        if ($item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw 'Links cannot be used as proof or key files.' }
    }
}
function Unprotect-LocalPrivacyText([string]$Hex,[byte[]]$Key) {
    $bytes=[Convert]::FromHexString($Hex);if($bytes.Length -lt 28){throw 'Invalid ciphertext.'}
    $length=$bytes.Length-28;$plain=[byte[]]::new($length);$cipher=[byte[]]::new($length)
    [Array]::Copy($bytes,12,$cipher,0,$length)
    $aes=[Security.Cryptography.AesGcm]::new($Key)
    try{$aes.Decrypt($bytes[0..11],$cipher,$bytes[($bytes.Length-16)..($bytes.Length-1)],$plain);return [Text.Encoding]::UTF8.GetString($plain)}
    finally{$aes.Dispose();[Array]::Clear($plain,0,$plain.Length)}
}
function Write-LocalPrivacyReceipt([string]$Path,$Payload,[byte[]]$Key) {
    $bytes=[Text.Encoding]::UTF8.GetBytes(($Payload|ConvertTo-Json -Depth 12 -Compress))
    $hmac=[Security.Cryptography.HMACSHA256]::new($Key)
    try{$signature=[Convert]::ToBase64String($hmac.ComputeHash($bytes))}finally{$hmac.Dispose()}
    $receipt=[Text.Encoding]::UTF8.GetBytes((@{payload=[Convert]::ToBase64String($bytes);signature=$signature}|ConvertTo-Json -Compress))
    $stream=[IO.File]::Open($Path,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
    try{$stream.Write($receipt);$stream.Flush($true)}finally{$stream.Dispose()}
    return Get-LocalProofHash $receipt
}
function Read-LocalPrivacyReceipt([string]$Path,[byte[]]$Key) {
    $receipt=Get-Content -LiteralPath $Path -Raw -Encoding utf8|ConvertFrom-Json
    $bytes=[Convert]::FromBase64String($receipt.payload);$actual=[Convert]::FromBase64String($receipt.signature)
    $hmac=[Security.Cryptography.HMACSHA256]::new($Key)
    try{$expected=$hmac.ComputeHash($bytes)}finally{$hmac.Dispose()}
    if($actual.Length -ne $expected.Length){throw 'Ledger signature mismatch.'}
    $difference=0;for($i=0;$i -lt $expected.Length;$i++){$difference=$difference -bor ($actual[$i] -bxor $expected[$i])}
    if($difference -ne 0){throw 'Ledger signature mismatch.'}
    return [Text.Encoding]::UTF8.GetString($bytes)|ConvertFrom-Json
}
