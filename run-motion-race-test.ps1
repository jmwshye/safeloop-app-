$ErrorActionPreference = 'Stop'
$pgBin = Join-Path $env:LOCALAPPDATA 'Programs/PostgreSQL/18/pgsql/bin'
$node = Join-Path $env:USERPROFILE '.cache/codex-runtimes/codex-primary-runtime/dependencies/node/bin/node.exe'
if (-not (Test-Path $node)) { $node = (Get-Command node.exe).Source }
$port = 54832
if ([Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners().Port -contains $port) {
    throw "Race test port $port is in use"
}
$run = Join-Path $PSScriptRoot ('.tmp/motion-race/' + [guid]::NewGuid().ToString('N'))
$data = Join-Path $run 'pgdata'
$report = Join-Path $run 'incidents.tap'
$secret = Join-Path $run 'db-password'
New-Item -ItemType Directory -Path $run | Out-Null
$key = [guid]::NewGuid().ToString('N')
[IO.File]::WriteAllText($secret, $key)
$started = $false
Push-Location (Join-Path $PSScriptRoot 'backend')
try {
    & "$pgBin/initdb.exe" -D $data -U motion -A scram-sha-256 --no-locale -E UTF8 "--pwfile=$secret" > (Join-Path $run 'init.log')
    if ($LASTEXITCODE -ne 0) { throw 'Database initialization failed' }
    & "$pgBin/pg_ctl.exe" start -D $data -l (Join-Path $run 'postgres.log') -o "-p $port -h 127.0.0.1" -w
    if ($LASTEXITCODE -ne 0) { throw 'Database startup failed' }
    $started = $true
    $env:PGPASSWORD = $key
    & "$pgBin/createdb.exe" -h 127.0.0.1 -p $port -U motion motion_race_test
    if ($LASTEXITCODE -ne 0) { throw 'Database creation failed' }
    $env:TEST_DATABASE_URL = "postgresql://motion:${key}@127.0.0.1:${port}/motion_race_test"
    & $node node_modules/@nestjs/cli/bin/nest.js build
    if ($LASTEXITCODE -ne 0) { throw 'Nest compilation failed' }
    & $node --test --test-reporter=tap test/incidents.test.mjs | Tee-Object -FilePath $report
    if ($LASTEXITCODE -ne 0) { throw "Incident tests failed; see $report" }
    Write-Output "Incident test report: $report"
} finally {
    if ($started) { & "$pgBin/pg_ctl.exe" stop -D $data -m fast -w }
    Remove-Item -LiteralPath $secret
    Pop-Location
}
