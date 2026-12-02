# 대상: run-server.ps1
# [목적] 프로젝트 전용 Maven과 로컬 설정으로 서버를 실행합니다. -Build는 웹 내보내기와 실행 JAR 생성을 선택합니다.
[CmdletBinding()]
param([switch]$Build)
$ErrorActionPreference='Stop'
$projectRoot=Split-Path $PSScriptRoot -Parent
$maven=Join-Path $projectRoot '.validation\tooling\apache-maven-3.9.16\bin\mvn.cmd'
$localJdkRoot=Join-Path $projectRoot '.validation\tooling'
$localJdk=Get-ChildItem -LiteralPath $localJdkRoot -Directory -Filter 'jdk-25*' -ErrorAction SilentlyContinue | Sort-Object Name -Descending | Select-Object -First 1
if($localJdk){$env:JAVA_HOME=$localJdk.FullName}
$java=if($env:JAVA_HOME){Join-Path $env:JAVA_HOME 'bin\java.exe'}else{(Get-Command java.exe -ErrorAction Stop).Source}
$previousErrorActionPreference=$ErrorActionPreference
$ErrorActionPreference='Continue'
$javaVersion=(& $java -version 2>&1 | Out-String)
$javaExitCode=$LASTEXITCODE
$ErrorActionPreference=$previousErrorActionPreference
if($javaExitCode -ne 0 -or $javaVersion -notmatch 'version "25(?:\.|")'){
    throw 'Java 25 is required to build and run gym-server. Install it under .validation/tooling/jdk-25* or set JAVA_HOME to a Java 25 installation.'
}
$env:PATH=(Join-Path $env:JAVA_HOME 'bin')+';'+$env:PATH
$config=(Join-Path $projectRoot '.validation\app\application-local.properties').Replace('\','/')
if(!(Test-Path -LiteralPath $config)){throw 'Run tools/prepare-dev-app.ps1 first.'}
if (!$env:GYM_CORS_ALLOWED_ORIGINS) {
    $env:GYM_CORS_ALLOWED_ORIGINS='http://localhost:8081,http://127.0.0.1:8081'
}
$repo=(Join-Path $projectRoot '.validation\m2')
$pom=Join-Path $projectRoot 'server\pom.xml'
# [처리 흐름] -Build이면 웹과 실행 JAR을 만들고, 옵션이 없으면 기존 실행 JAR을 시작합니다.
if($Build){
    # 공통 React 프런트엔드를 서버 JAR에 함께 포함합니다.
    & npm.cmd --prefix (Join-Path $projectRoot 'mobile') run export:web
    if($LASTEXITCODE -ne 0){throw 'Frontend export failed'}
    $staticOutput = [IO.Path]::GetFullPath((Join-Path $projectRoot 'server\target\classes\static'))
    $targetRoot = [IO.Path]::GetFullPath((Join-Path $projectRoot 'server\target')) + [IO.Path]::DirectorySeparatorChar
    if (!$staticOutput.StartsWith($targetRoot, [StringComparison]::OrdinalIgnoreCase)) { throw 'Unexpected static output path' }
    if (Test-Path -LiteralPath $staticOutput) { Remove-Item -LiteralPath $staticOutput -Recurse -Force }
    & $maven -f $pom "-Dmaven.repo.local=$repo" package
} else {
    $jar=Join-Path $projectRoot 'server\target\gym-server-0.1.0-exec.jar'
    if(!(Test-Path -LiteralPath $jar)){throw 'Build first: tools/run-server.ps1 -Build'}
    & $java -jar $jar "--spring.config.additional-location=file:$config"
}
if($LASTEXITCODE -ne 0){exit $LASTEXITCODE}

