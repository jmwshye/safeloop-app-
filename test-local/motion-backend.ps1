param([Parameter(Mandatory)][ValidateSet('Start','LocalAlert','Verify','VerifyBuddy','VerifyLocation','VerifyCrew','Stop')][string]$Action)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$back = Join-Path $root 'backend'
$state = Join-Path $root '.tmp/motion-nest'
$active = Join-Path $state 'active.txt'
$pgBin = Join-Path $env:USERPROFILE 'AppData/Local/Programs/PostgreSQL/18/pgsql/bin'
$node = Join-Path $env:USERPROFILE '.cache/codex-runtimes/codex-primary-runtime/dependencies/node/bin/node.exe'
if (-not (Test-Path $node)) { $node = (Get-Command node.exe).Source }
$pgPort = '54822'
$apiPort = '43122'

function CheckExit([string]$operation) {
    if ($LASTEXITCODE -ne 0) { throw "$operation failed (exit $LASTEXITCODE)" }
}
function StartNode([string[]]$arguments, [string]$label) {
    $job = Start-Process $node -ArgumentList $arguments -WorkingDirectory $back -PassThru -WindowStyle Hidden `
        -RedirectStandardOutput (Join-Path $run "$label.out") -RedirectStandardError (Join-Path $run "$label.err")
    @{ id = $job.Id; start = $job.StartTime.ToUniversalTime().Ticks.ToString() } |
        ConvertTo-Json | Set-Content (Join-Path $run "$label.process")
    return $job
}
function StopTestServices {
    foreach ($label in @('watcher','nest')) {
        $record = Join-Path $run "$label.process"
        if (Test-Path $record) {
            $details = Get-Content -Raw $record | ConvertFrom-Json
            $job = Get-Process -Id $details.id -ErrorAction SilentlyContinue
            if ($job -and $job.StartTime.ToUniversalTime().Ticks.ToString() -eq $details.start -and $job.ProcessName -eq 'node') {
                $job.Kill()
                $job.WaitForExit(5000) | Out-Null
            }
        }
    }
    if (Test-Path (Join-Path $pgdata 'postmaster.pid')) {
        & "$pgBin/pg_ctl.exe" stop -D $pgdata -m fast -w
        CheckExit 'Stopping dedicated PostgreSQL'
    }
    # All paths below are individual fixture files created by this run.
    foreach ($entry in @($active, (Join-Path $state 'current.json'), (Join-Path $run 'fixture.json'), (Join-Path $run 'db-password'))) {
        if (Test-Path -LiteralPath $entry) { Remove-Item -LiteralPath $entry }
    }
}

if ($Action -eq 'Start') {
    if (Test-Path $active) { throw "A dedicated run already exists. Use Verify/Stop for that run. State: $active" }
    foreach ($port in @([int]$pgPort,[int]$apiPort)) {
        if ([Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners().Port -contains $port) {
            throw "Test port $port is already occupied"
        }
    }
    $runId = [guid]::NewGuid().ToString('N')
    $run = Join-Path $state $runId
    New-Item -ItemType Directory -Path $run -Force | Out-Null
    [IO.File]::WriteAllText($active, $runId)
} else {
    if (-not (Test-Path $active)) {
        if ($Action -eq 'Stop') { return }
        throw 'No running test backend'
    }
    $runId = (Get-Content $active -Raw).Trim()
    if ($runId -notmatch '^[a-f0-9]{32}$') { throw 'Invalid run identifier' }
    $run = Join-Path $state $runId
}
$pgdata = Join-Path $run 'pgdata'
if ($Action -eq 'Stop') { StopTestServices; return }
$passwordFile = Join-Path $run 'db-password'
if ($Action -eq 'Start') { [IO.File]::WriteAllText($passwordFile, [guid]::NewGuid().ToString('N')) }
$key = [IO.File]::ReadAllText($passwordFile)
$env:DATABASE_URL = "postgresql://motion:${key}@127.0.0.1:${pgPort}/motion_integration_test"
if ($Action -eq 'LocalAlert') {
    & $node (Join-Path $back 'test-local/motion-db.mjs') local-alert $run
    CheckExit 'Reading the test buddy alert'
    return
}
if ($Action -in 'Verify','VerifyBuddy','VerifyLocation','VerifyCrew') {
    $mode = if ($Action -eq 'VerifyBuddy') { 'verify-buddy' } elseif ($Action -eq 'VerifyLocation') { 'verify-location' } elseif ($Action -eq 'VerifyCrew') { 'verify-crew' } else { 'verify' }
    & $node (Join-Path $back 'test-local/motion-db.mjs') $mode $run
    CheckExit 'Database assertions'
    Copy-Item (Join-Path $run 'db-result.json') (Join-Path $state 'latest-result.json')
    return
}
Push-Location $back
try {
    if (-not (Test-Path 'node_modules/@nestjs/core/package.json')) {
        & npm.cmd ci --offline --no-audit --no-fund --cache (Join-Path $env:USERPROFILE 'AppData/Local/npm-cache')
        CheckExit 'Offline npm dependency installation'
    }
    & $node node_modules/@nestjs/cli/bin/nest.js build
    CheckExit 'Nest build'
    & "$pgBin/initdb.exe" -D $pgdata -U motion -A scram-sha-256 --no-locale -E UTF8 "--pwfile=$passwordFile" > (Join-Path $run 'init.log')
    CheckExit 'initdb'
    # PostgreSQL inherits pg_ctl's output handle. Send it to a file so a piped caller does not wait on the server forever.
    $pg = Start-Process "$pgBin/pg_ctl.exe" -PassThru -WindowStyle Hidden -RedirectStandardOutput (Join-Path $run 'pg_ctl.log') `
        -ArgumentList @('start', '-D', ('"{0}"' -f $pgdata), '-l', ('"{0}"' -f (Join-Path $run 'postgres.log')), '-o', ('"-p {0} -h 127.0.0.1"' -f $pgPort), '-w')
    $null = $pg.Handle  # keep the handle so ExitCode is readable after exit
    if (-not $pg.WaitForExit(60000) -or $pg.ExitCode -ne 0) { throw 'Starting dedicated PostgreSQL failed' }
    $env:PGPASSWORD = $key
    & "$pgBin/createdb.exe" -h 127.0.0.1 -p $pgPort -U motion motion_integration_test
    CheckExit 'Test database creation'
    & $node dist/migrate.js
    CheckExit 'Drizzle migrations'
    $env:HOST = '127.0.0.1'
    $env:PORT = $apiPort
    $env:FIREBASE_PROJECT_ID = ''
    $env:GOOGLE_APPLICATION_CREDENTIALS = ''
    $api = StartNode @('dist/main.js') 'nest'
    $watch = StartNode @('test-local/motion-db.mjs','seed-watch',('"{0}"' -f $run)) 'watcher'
    $ready = $false
    for ($i=0; $i -lt 80; $i++) {
        if ($api.HasExited -or $watch.HasExited) { throw "Test process exited during startup. See $run" }
        if (Test-Path (Join-Path $run 'fixture.json')) {
            try { $ready = (Invoke-RestMethod "http://127.0.0.1:$apiPort/health").database -eq 'up' } catch {}
        }
        if ($ready) { break }
        Start-Sleep -Milliseconds 250
    }
    if (-not $ready) { throw "Test startup timed out. See $run" }
    Copy-Item (Join-Path $run 'fixture.json') (Join-Path $state 'current.json')
    Write-Output "Local Nest, migrated DB and read-only incident observer ready. Run $runId"
} catch {
    StopTestServices
    throw
} finally {
    Pop-Location
}
