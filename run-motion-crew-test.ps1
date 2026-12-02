# Four emulators on one local server: the worker phone plus three colleague phones (near 6 m, mid 30 m, buddy 80 m).
# Every phone runs the real app and uploads its own emulator GPS position. The worker phone replays an impact;
# the near phone declines on screen, the mid phone accepts on screen, the far buddy must never be called.
# Emulator results are not field performance.
param([switch]$KeepEmulators)

$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = New-Object System.Text.UTF8Encoding($false)
$stateDir = Join-Path $PSScriptRoot '.tmp/motion-app-tests'
$deviceSdk = (Resolve-Path (Join-Path $PSScriptRoot '../local-preview/cache/android/sdk')).Path
$compileSdk = (Resolve-Path (Join-Path $PSScriptRoot '../app-nest-integration/.tmp/android-sdk')).Path
$adb = Join-Path $deviceSdk 'platform-tools/adb.exe'
$emulator = Join-Path $deviceSdk 'emulator/emulator.exe'
$env:ANDROID_AVD_HOME = Join-Path $stateDir 'avd'
$env:ANDROID_HOME = $deviceSdk
$env:ANDROID_SDK_ROOT = $deviceSdk
if (-not $env:JAVA_HOME) {
    $env:JAVA_HOME = Join-Path $env:ProgramFiles 'Unity/Hub/Editor/6000.5.3f1/Editor/Data/PlaybackEngines/AndroidPlayer/OpenJDK'
}
$backend = Join-Path $PSScriptRoot 'test-local/motion-backend.ps1'
$phones = @(
    @{ who = 'worker'; avd = 'SafeLoop_Motion22_Local'; port = 5590 },
    @{ who = 'buddy'; avd = 'SafeLoop_Motion22_Buddy'; port = 5582 },
    @{ who = 'near'; avd = 'SafeLoop_Motion22_Crew3'; port = 5584 },
    @{ who = 'mid'; avd = 'SafeLoop_Motion22_Crew4'; port = 5586 }
)
foreach ($phone in $phones) { $phone.serial = "emulator-$($phone.port)"; $phone.own = $false }

function Adb($phone) {
    $rest = $args
    & $adb -s $phone.serial @rest
    if ($LASTEXITCODE -ne 0) { throw "ADB '$($rest[0])' failed on $($phone.who) ($($phone.serial))" }
}
function IsOurs($phone) { return @(& $adb -s $phone.serial emu avd name 2>$null) -contains $phone.avd }

foreach ($phone in $phones) {
    $avd = Join-Path $env:ANDROID_AVD_HOME "$($phone.avd).avd"
    New-Item -ItemType Directory -Path $avd -Force | Out-Null
    if (-not (Test-Path (Join-Path $avd 'config.ini'))) {
        @('avd.ini.encoding=UTF-8', "path=$avd", 'target=android-35') |
            Set-Content -LiteralPath (Join-Path $env:ANDROID_AVD_HOME "$($phone.avd).ini") -Encoding ascii
        @("avd.ini.displayname=$($phone.avd)", "AvdId=$($phone.avd)", 'abi.type=x86_64', 'hw.cpu.arch=x86_64',
          'hw.cpu.ncore=2', 'hw.ramSize=2048', 'hw.keyboard=yes', 'hw.lcd.width=720',
          'hw.lcd.height=1280', 'hw.lcd.density=320', 'hw.gpu.enabled=yes', 'hw.gpu.mode=swiftshader',
          'image.sysdir.1=system-images\android-35\default\x86_64\', 'tag.id=default',
          'tag.display=Default', 'disk.dataPartition.size=2G', 'showDeviceFrame=no') |
            Set-Content -LiteralPath (Join-Path $avd 'config.ini') -Encoding ascii
    }
}

& $adb start-server
if ($LASTEXITCODE -ne 0) { throw 'Could not start ADB' }
$backendOwned = $false
$jobs = @()
$env:MOTION_LOCATION = ''
$env:MOTION_CREW = '1'
try {
    $connected = & $adb devices
    foreach ($phone in $phones) {
        if ($connected -match "^$($phone.serial)\s") {
            if (-not (IsOurs $phone)) { throw "$($phone.serial) belongs to another device." }
            $phone.own = $true
            continue
        }
        $launchArgs = @('-avd', $phone.avd, '-port', $phone.port, '-no-window', '-no-audio',
            '-no-boot-anim', '-no-snapshot', '-feature', '-Vulkan', '-gpu', 'swiftshader', '-dns-server', '127.0.0.1')
        $phone.process = Start-Process -FilePath $emulator -ArgumentList $launchArgs -WindowStyle Hidden -PassThru `
            -RedirectStandardOutput (Join-Path $stateDir "$($phone.avd).out.log") `
            -RedirectStandardError (Join-Path $stateDir "$($phone.avd).err.log")
    }
    $deadline = [DateTime]::UtcNow.AddMinutes(8)
    do {
        Start-Sleep -Seconds 3
        $connected = & $adb devices
        $pending = 0
        foreach ($phone in $phones) {
            if ($phone.booted) { continue }
            if ($connected -match "^$($phone.serial)\s+device$") {
                if (-not (IsOurs $phone)) { throw "$($phone.serial) belongs to another device." }
                $phone.own = $true
                if ((& $adb -s $phone.serial shell getprop sys.boot_completed) -eq '1') { $phone.booted = $true; continue }
            }
            if ($phone.process -and $phone.process.HasExited -and $phone.process.ExitCode -ne 0) { throw "$($phone.avd) failed to start; check $stateDir" }
            $pending++
        }
    } while ($pending -and [DateTime]::UtcNow -lt $deadline)
    if ($pending) { throw "Timed out waiting for $pending emulator(s); check $stateDir" }
    Write-Output "Emulators ready: $(($phones | ForEach-Object { "$($_.who)=$($_.serial)" }) -join ', ')"

    $env:ANDROID_HOME = $compileSdk
    $env:ANDROID_SDK_ROOT = $compileSdk
    & (Join-Path $PSScriptRoot 'gradlew.bat') --project-dir $PSScriptRoot --offline --no-daemon --console=plain :app:assembleDebug :app:assembleDebugAndroidTest
    if ($LASTEXITCODE -ne 0) { throw 'APK build failed' }
    $run = Join-Path $stateDir ((Get-Date -Format 'yyyyMMdd-HHmmss-fff') + '-crew')
    New-Item -ItemType Directory -Path $run | Out-Null
    Write-Output "Device reports: $run"

    & $backend Start
    $backendOwned = $true
    $serverState = Join-Path $PSScriptRoot '.tmp/motion-nest'
    $fixture = (Get-Content -Raw (Join-Path $serverState 'current.json') | ConvertFrom-Json).'impact-then-still'
    Get-Content (Join-Path $serverState 'active.txt') | Set-Content (Join-Path $run 'backend-run.txt')
    if ($fixture.email -ne 'impact-then-still@motion.test' -or $fixture.siteId -notmatch '^[a-fA-F0-9-]{36}$' -or
        $fixture.password -notmatch '^[a-fA-F0-9]{20}$' -or @($fixture.crew).Count -ne 3) { throw 'Invalid crew fixture' }
    $inv = [Globalization.CultureInfo]::InvariantCulture

    foreach ($phone in $phones) {
        if (-not (IsOurs $phone)) { throw "Refusing to reset test data outside $($phone.avd)" }
        Adb $phone shell cmd connectivity airplane-mode enable
        Adb $phone shell svc wifi disable
        Adb $phone shell svc data disable
        Adb $phone shell input keyevent KEYCODE_WAKEUP
        Adb $phone shell wm dismiss-keyguard
        Adb $phone install -r (Join-Path $PSScriptRoot 'app/build/outputs/apk/debug/app-debug.apk') | Out-Null
        Adb $phone install -r (Join-Path $PSScriptRoot 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk') | Out-Null
        Adb $phone reverse tcp:43122 tcp:43122 | Out-Null
        Adb $phone shell pm clear com.safeloop.app | Out-Null
        foreach ($permission in 'POST_NOTIFICATIONS','ACCESS_FINE_LOCATION','ACCESS_COARSE_LOCATION') {
            Adb $phone shell pm grant com.safeloop.app "android.permission.$permission"
        }
        Adb $phone shell cmd location set-location-enabled true
        $member = @($fixture.crew) | Where-Object { $_.who -eq $phone.who }
        $latitude = if ($member) { [double]$member.latitude } else { [double]$fixture.origin.latitude }
        $longitude = if ($member) { [double]$member.longitude } else { [double]$fixture.origin.longitude }
        Adb $phone emu geo fix $longitude.ToString('F8', $inv) $latitude.ToString('F8', $inv) | Out-Null
        Adb $phone logcat -c
        $before = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
        $androidTime = [long](Adb $phone shell date '+%s%3N')
        "who=$($phone.who) androidMs=$androidTime hostMs=$before lagMs=$($before - $androidTime)" |
            Add-Content -LiteralPath (Join-Path $run 'clocks.txt')
    }

    $failures = @()
    foreach ($phone in $phones | Where-Object { $_.who -ne 'worker' }) {
        $member = @($fixture.crew) | Where-Object { $_.who -eq $phone.who }
        if ($member.email -notmatch '@motion\.test$' -or $member.password -notmatch '^[a-fA-F0-9]{20}$') { throw "Invalid credentials for $($phone.who)" }
        $argsList = @('-s', $phone.serial, 'shell', 'am', 'instrument', '-w', '-r',
            '-e', 'class', 'com.safeloop.app.MotionCrewApiTest#colleague',
            '-e', 'who', $phone.who, '-e', 'action', $member.action,
            '-e', 'email', $member.email, '-e', 'password', $member.password,
            '-e', 'siteId', $fixture.siteId, '-e', 'userId', $member.userId, '-e', 'workerId', $fixture.workerId,
            'com.safeloop.app.test/androidx.test.runner.AndroidJUnitRunner')
        $phone.job = Start-Process $adb -ArgumentList $argsList -PassThru -WindowStyle Hidden `
            -RedirectStandardOutput (Join-Path $run "$($phone.who)-instrumentation.txt") `
            -RedirectStandardError (Join-Path $run "$($phone.who)-adb.err")
        $jobs += $phone
    }
    try {
        $deadline = [DateTime]::UtcNow.AddSeconds(90)
        foreach ($phone in $jobs) {
            do {
                if ((& $adb -s $phone.serial logcat -d -s MotionCrew:I) -match "READY who=$($phone.who)") { break }
                if ($phone.job.HasExited -or [DateTime]::UtcNow -ge $deadline) { throw "$($phone.who) phone never reached its ready screen" }
                Start-Sleep -Milliseconds 300
            } while ($true)
        }
        Write-Output 'Colleague phones ready; replaying the impact on the worker phone'
        $worker = $phones[0]
        $report = Adb $worker shell am instrument -w -r -e class 'com.safeloop.app.MotionLocalApiTest#impactThenStill' -e siteId $fixture.siteId -e workerEmail $fixture.email -e workerPassword $fixture.password -e serverUrl http://127.0.0.1:43122 -e warmupMs 14000 -e observeMs 40000 com.safeloop.app.test/androidx.test.runner.AndroidJUnitRunner
        $report | Set-Content -LiteralPath (Join-Path $run 'worker-instrumentation.txt') -Encoding UTF8
        $report | Select-String '^OK \(|FAILURES!!!|Error'
        if (-not ($report -match '^OK \(1 test\)\s*$')) { $failures += 'worker' }
        foreach ($phone in $jobs) {
            $member = @($fixture.crew) | Where-Object { $_.who -eq $phone.who }
            if ($member.action -eq 'idle') { Adb $phone shell run-as com.safeloop.app touch files/crew-done }
        }
        foreach ($phone in $jobs) {
            if (-not $phone.job.WaitForExit(60000)) { $failures += "$($phone.who) timeout"; continue }
            $peer = Get-Content -Encoding UTF8 -LiteralPath (Join-Path $run "$($phone.who)-instrumentation.txt")
            if (-not ($peer -match '^OK \(1 test\)\s*$')) { $failures += $phone.who }
        }
    } finally {
        foreach ($phone in $phones) {
            if ($phone.job -and -not $phone.job.HasExited) {
                & $adb -s $phone.serial shell am force-stop com.safeloop.app
                $phone.job.WaitForExit(5000) | Out-Null
            }
            $log = & $adb -s $phone.serial logcat -d -s MotionCrew:I MotionLocalApi:I SafetyMotion:D AndroidRuntime:E TestRunner:E
            $log | Set-Content -LiteralPath (Join-Path $run "$($phone.who)-device.log") -Encoding UTF8
            $log | Select-String 'MotionCrew: |MotionLocalApi: '
        }
    }
    if ($failures) { Write-Output "Phone-side failures: $($failures -join ', ')" }
    & $backend VerifyCrew
    Copy-Item -LiteralPath (Join-Path $serverState 'latest-result.json') -Destination (Join-Path $run 'db-result.json')
    if ($failures) { throw "Android tests failed: $($failures -join ', '). See $run" }
    Write-Output "Crew test passed. Reports: $run"
} finally {
    try {
        if (-not $KeepEmulators) {
            foreach ($phone in $phones) { if ($phone.own -and (IsOurs $phone)) { & $adb -s $phone.serial emu kill | Out-Null } }
        }
    } finally {
        $env:MOTION_CREW = ''
        if ($backendOwned) { & $backend Stop }
    }
}
