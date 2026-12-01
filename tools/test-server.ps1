# [목적] 개발 DB의 구조만 복사한 임시 DB에서 서버 테스트를 실행하고 종료 후 제거합니다.
param([string]$Test)
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path $PSScriptRoot -Parent
$validationRoot = (Resolve-Path -LiteralPath (Join-Path $projectRoot '.validation')).Path
$connection = Get-Content -LiteralPath (Join-Path $validationRoot 'dev-postgres/connection.json') -Raw | ConvertFrom-Json
$pgBin = 'C:\Program Files\PostgreSQL\15\bin'
$testDatabase = 'gym_test_' + [guid]::NewGuid().ToString('N')
$runDirectory = Join-Path $validationRoot $testDatabase
$created = $false
$previousPassword = $env:PGPASSWORD
$previousJava = $env:JAVA_HOME
$previousPath = $env:PATH

# [기능] PostgreSQL 작업 실패 시 이후 단계로 진행하지 않습니다.
function Invoke-TestPostgres([string]$Tool, [string[]]$Arguments) {
    & (Join-Path $pgBin $Tool) @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Tool failed (exit $LASTEXITCODE)" }
}

try {
    # [처리 흐름] 이름·경로를 검사한 임시 DB만 생성합니다. 회원 데이터는 복사하지 않습니다.
    if ($testDatabase -notmatch '^gym_test_[0-9a-f]{32}$') { throw 'Unexpected test database name.' }
    if ([IO.Path]::GetDirectoryName([IO.Path]::GetFullPath($runDirectory)) -ne $validationRoot) { throw 'Unexpected test output path.' }
    New-Item -ItemType Directory -Path $runDirectory | Out-Null
    $env:PGPASSWORD = $connection.password
    $pgArgs = @('-h', $connection.host, '-p', "$($connection.port)", '-U', $connection.user, '-w')
    $schemaPath = Join-Path $runDirectory 'schema.sql'
    Invoke-TestPostgres 'pg_dump.exe' ($pgArgs + @('-d', $connection.database, '--schema-only', '-f', $schemaPath))
    Invoke-TestPostgres 'createdb.exe' ($pgArgs + @('-T', 'template0', $testDatabase))
    $created = $true
    $sqlArgs = $pgArgs + @('-X', '-d', $testDatabase, '-v', 'ON_ERROR_STOP=1', '-q')
    Invoke-TestPostgres 'psql.exe' ($sqlArgs + @('-f', $schemaPath))
    Invoke-TestPostgres 'psql.exe' ($sqlArgs + @('-f', (Join-Path $projectRoot 'db/015_notifications_runtime.sql')))
    Invoke-TestPostgres 'psql.exe' ($sqlArgs + @('-f', (Join-Path $projectRoot 'db/016_notification_sse.sql')))
    Invoke-TestPostgres 'psql.exe' ($sqlArgs + @('-f', (Join-Path $projectRoot 'db/017_scheduled_notifications.sql')))
    Invoke-TestPostgres 'psql.exe' ($sqlArgs + @('-f', (Join-Path $projectRoot 'db/018_notice_deletion.sql')))
    Invoke-TestPostgres 'psql.exe' ($sqlArgs + @('-f', (Join-Path $projectRoot 'db/019_notice_immediate_publication.sql')))
    Invoke-TestPostgres 'psql.exe' ($sqlArgs + @('-f', (Join-Path $projectRoot 'db/020_pause_admin_deletion.sql')))
    Invoke-TestPostgres 'psql.exe' ($sqlArgs + @('-f', (Join-Path $projectRoot 'db/021_member_withdrawal.sql')))
    Invoke-TestPostgres 'psql.exe' ($sqlArgs + @('-f', (Join-Path $projectRoot 'db/022_privacy_worker.sql')))
    Invoke-TestPostgres 'psql.exe' ($sqlArgs + @('-f', (Join-Path $projectRoot 'db/024_local_privacy_completion.sql')))
    Invoke-TestPostgres 'psql.exe' ($sqlArgs + @('-f', (Join-Path $projectRoot 'db/023_admin_deletion_status.sql')))
    # 최신 가입 거절 제약도 빈 임시 DB에 반영합니다. 개발 DB에는 쓰지 않습니다.
    Invoke-TestPostgres 'psql.exe' ($sqlArgs + @('-f', (Join-Path $projectRoot 'db/011_registration_rejection.sql')))
    Invoke-TestPostgres 'psql.exe' ($sqlArgs + @('-c', "GRANT CONNECT ON DATABASE $testDatabase TO gym_app"))

    $testConfig = Join-Path $runDirectory 'application-test.properties'
    @"
spring.datasource.url=jdbc:postgresql://$($connection.host):$($connection.port)/$testDatabase
gym.bootstrap=false
gym.pt.scheduling-enabled=false
gym.streak.scheduling-enabled=false
gym.notifications.scheduling-enabled=false
"@ | Set-Content -LiteralPath $testConfig -Encoding ascii
    $jdk = Get-ChildItem -LiteralPath (Join-Path $validationRoot 'tooling') -Directory -Filter 'jdk-25*' | Sort-Object Name -Descending | Select-Object -First 1
    if (!$jdk) { throw 'Project JDK 25 was not found.' }
    $env:JAVA_HOME = $jdk.FullName
    $env:PATH = (Join-Path $jdk.FullName 'bin') + ';' + $env:PATH
    $localConfig = (Join-Path $validationRoot 'app/application-local.properties').Replace('\', '/')
    $testConfig = $testConfig.Replace('\', '/')
    $mavenArgs = @('-f', (Join-Path $projectRoot 'server/pom.xml'), "-Dmaven.repo.local=$(Join-Path $validationRoot 'm2')", "-Dspring.config.additional-location=file:$localConfig,file:$testConfig")
    if ($Test) { $mavenArgs += "-Dtest=$Test" }
    $mavenArgs += 'test'
    & (Join-Path $validationRoot 'tooling/apache-maven-3.9.16/bin/mvn.cmd') @mavenArgs
    if ($LASTEXITCODE -ne 0) { throw 'Server tests failed. See server/target/surefire-reports.' }
} finally {
    # [처리 흐름] 성공·실패와 무관하게 이번 실행이 만든 임시 DB와 출력물만 제거합니다.
    try {
        if ($created) { Invoke-TestPostgres 'dropdb.exe' ($pgArgs + @('--force', $testDatabase)) }
        if (Test-Path -LiteralPath $runDirectory) {
            $resolvedRun = (Resolve-Path -LiteralPath $runDirectory).Path
            if ([IO.Path]::GetDirectoryName($resolvedRun) -ne $validationRoot -or (Split-Path $resolvedRun -Leaf) -notmatch '^gym_test_[0-9a-f]{32}$') { throw 'Refusing unexpected cleanup path.' }
            if ((Get-Item -LiteralPath $resolvedRun).Attributes -band [IO.FileAttributes]::ReparsePoint) { throw 'Refusing linked cleanup path.' }
            Remove-Item -LiteralPath $resolvedRun -Recurse -Force
        }
    } finally {
        $env:PGPASSWORD = $previousPassword
        $env:JAVA_HOME = $previousJava
        $env:PATH = $previousPath
    }
}
