# 임시 PostgreSQL을 띄워 백엔드 검사를 로컬에서 실행한다. 원격·공용 DB는 쓰지 않는다.
# 사용: .\run-backend-tests.ps1            (전체)
#       .\run-backend-tests.ps1 incidents  (test/incidents.test.mjs만)
param([string]$Only = '')
$ErrorActionPreference = 'Stop'
$pgBin = Join-Path $env:LOCALAPPDATA 'Programs/PostgreSQL/18/pgsql/bin'
$node = Join-Path $env:USERPROFILE '.cache/codex-runtimes/codex-primary-runtime/dependencies/node/bin/node.exe'
if (-not (Test-Path $node)) { $node = (Get-Command node.exe).Source }
$port = 54842
if ([Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners().Port -contains $port) {
    throw "Test port $port is in use"
}
$run = Join-Path $PSScriptRoot ('.tmp/backend-tests/' + [guid]::NewGuid().ToString('N'))
$data = Join-Path $run 'pgdata'
$report = Join-Path $run 'tests.tap'
$secret = Join-Path $run 'db-password'
New-Item -ItemType Directory -Path $run | Out-Null
$key = [guid]::NewGuid().ToString('N')
[IO.File]::WriteAllText($secret, $key)
$started = $false
Push-Location (Join-Path $PSScriptRoot 'backend')
try {
    & "$pgBin/initdb.exe" -D $data -U safeloop -A scram-sha-256 --no-locale -E UTF8 "--pwfile=$secret" > (Join-Path $run 'init.log')
    if ($LASTEXITCODE -ne 0) { throw 'Database initialization failed' }
    & "$pgBin/pg_ctl.exe" start -D $data -l (Join-Path $run 'postgres.log') -o "-p $port -h 127.0.0.1" -w
    if ($LASTEXITCODE -ne 0) { throw 'Database startup failed' }
    $started = $true
    $env:PGPASSWORD = $key
    & "$pgBin/createdb.exe" -h 127.0.0.1 -p $port -U safeloop safeloop_local_test
    if ($LASTEXITCODE -ne 0) { throw 'Database creation failed' }
    $env:TEST_DATABASE_URL = "postgresql://safeloop:${key}@127.0.0.1:${port}/safeloop_local_test"
    & $node node_modules/@nestjs/cli/bin/nest.js build
    if ($LASTEXITCODE -ne 0) { throw 'Nest compilation failed' }
    $files = @(if ($Only) { "test/$Only.test.mjs" } else { Get-ChildItem test -Filter *.test.mjs | ForEach-Object { "test/$($_.Name)" } })
    & $node --test --test-concurrency=1 --test-reporter=tap @files | Out-File -FilePath $report -Encoding utf8
    $failed = $LASTEXITCODE -ne 0
    Select-String -Path $report -Pattern '^# (tests|pass|fail|skipped) ' | ForEach-Object { $_.Line }
    Write-Output "Report: $report"
    if ($failed) { throw "Backend tests failed; see $report" }
} finally {
    if ($started) { & "$pgBin/pg_ctl.exe" stop -D $data -m fast -w | Out-Null }
    Remove-Item -LiteralPath $secret -ErrorAction SilentlyContinue
    Remove-Item Env:PGPASSWORD, Env:TEST_DATABASE_URL -ErrorAction SilentlyContinue
    Pop-Location
}
