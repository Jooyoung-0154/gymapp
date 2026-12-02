# 대상: review-privacy-request.ps1
# 운영자의 보존 판단과 근거 참조를 기록합니다. 법률·보존 기간을 자동 결정하지 않습니다.
#Requires -Version 7.2
[CmdletBinding(DefaultParameterSetName='None')]
param(
 [Parameter(Mandatory)][long]$RequestId,
 [Parameter(Mandatory)][long]$OperatorAccountId,
 [Parameter(Mandatory)][string]$ReviewReference,
 [Parameter(Mandatory,ParameterSetName='None')][switch]$NoRetention,
 [Parameter(Mandatory,ParameterSetName='Retain')][long]$RetentionRuleId,
 [Parameter(Mandatory,ParameterSetName='Retain')][string]$RetentionStart,
 [string]$OwnerConfig
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'privacy-worker-common.ps1')
$taskRoot = Split-Path $PSScriptRoot -Parent
if (!$OwnerConfig) { $OwnerConfig = Join-Path $taskRoot '.validation/dev-postgres/connection.json' }
if ($RequestId -le 0 -or $OperatorAccountId -le 0 -or [string]::IsNullOrWhiteSpace($ReviewReference) -or $ReviewReference.Length -gt 200) { throw 'Request, operator, and review reference are required.' }
$owner = Get-Content -LiteralPath $OwnerConfig -Raw -Encoding utf8 | ConvertFrom-Json
$reference = ConvertTo-PrivacySqlText $ReviewReference
if ($PSCmdlet.ParameterSetName -eq 'Retain') {
    if ($RetentionRuleId -le 0 -or $RetentionStart -notmatch '(Z|[+-][0-9]{2}:[0-9]{2})$') { throw 'Retention rule and explicit timezone are required.' }
    $start = [DateTimeOffset]::Parse($RetentionStart).ToUniversalTime().ToString('o')
    $dateSql = ConvertTo-PrivacySqlText $start
    $sql = "SELECT gym.review_member_purge($RequestId,$OperatorAccountId,'RETAIN',$reference,$RetentionRuleId,${dateSql}::timestamptz);"
} else {
    $sql = "SELECT gym.review_member_purge($RequestId,$OperatorAccountId,'NONE',$reference);"
}
$null = Invoke-PrivacySql $owner $sql
Write-Output "Review saved for request $RequestId. No member data was purged."
