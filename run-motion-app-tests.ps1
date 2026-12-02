param([switch]$PrepareOnly, [switch]$LocalApi, [switch]$UsePreparedBackend, [switch]$Buddy, [switch]$PrepareBuddy, [switch]$BackgroundBuddy, [switch]$Location)

$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = New-Object System.Text.UTF8Encoding($false)
$stateDir = Join-Path $PSScriptRoot '.tmp/motion-app-tests'
$deviceSdk = (Resolve-Path (Join-Path $PSScriptRoot '../local-preview/cache/android/sdk')).Path
$compileSdk = (Resolve-Path (Join-Path $PSScriptRoot '../app-nest-integration/.tmp/android-sdk')).Path
$adb = Join-Path $deviceSdk 'platform-tools/adb.exe'
$emulator = Join-Path $deviceSdk 'emulator/emulator.exe'
$buddyName = 'SafeLoop_Motion22_Buddy'
$buddyPort = 5582
$buddySerial = "emulator-$buddyPort"
if ($PrepareBuddy -and -not $PrepareOnly) { throw 'PrepareBuddy requires PrepareOnly' }
if ($BackgroundBuddy) { $Buddy = $true }
if ($Buddy) { $LocalApi = $true }
# 위치 시나리오: 작업자 폰 1대 + 위치만 있는 가상 동료 2명. 충격 후 거리순 호출과 10초 수신 미확인 추가 호출을 확인한다.
if ($Location) { if ($Buddy) { throw 'Location runs without the buddy emulator' }; $LocalApi = $true; $env:MOTION_LOCATION = '1' } else { $env:MOTION_LOCATION = '' }
$name = if ($PrepareBuddy) { $buddyName } else { 'SafeLoop_Motion22_Local' }
$port = if ($PrepareBuddy) { $buddyPort } else { 5590 }
$serial = "emulator-$port"
$env:ANDROID_AVD_HOME = Join-Path $stateDir 'avd'
$env:ANDROID_HOME = $deviceSdk
$env:ANDROID_SDK_ROOT = $deviceSdk
if (-not $env:JAVA_HOME) {
    $env:JAVA_HOME = Join-Path $env:ProgramFiles 'Unity/Hub/Editor/6000.5.3f1/Editor/Data/PlaybackEngines/AndroidPlayer/OpenJDK'
}
$avd = Join-Path $env:ANDROID_AVD_HOME "$name.avd"
$backend = Join-Path $PSScriptRoot 'test-local/motion-backend.ps1'
$backendOwned = $false
if ($UsePreparedBackend -and -not $LocalApi) { throw 'UsePreparedBackend requires LocalApi' }

function Device {
    & $adb -s $serial @args
    if ($LASTEXITCODE -ne 0) { throw "ADB command '$($args[0])' failed on $serial" }
}

function IsOurDevice {
    return @(& $adb -s $serial emu avd name 2>$null) -contains $name
}

function PeerDevice {
    & $adb -s $buddySerial @args
    if ($LASTEXITCODE -ne 0) { throw "Buddy ADB command '$($args[0])' failed on $buddySerial" }
}

function IsOurBuddy {
    return @(& $adb -s $buddySerial emu avd name 2>$null) -contains $buddyName
}

function StartBuddyTest($case, $method, $fixture) {
    if (-not (IsOurBuddy)) { throw "Refusing to reset test data outside $buddyName" }
    if ($fixture.buddyEmail -ne "$case-buddy@motion.test" -or $fixture.buddyPassword -notmatch '^[a-fA-F0-9]{20}$') {
        throw "Invalid buddy credentials for $case"
    }
    PeerDevice shell pm clear com.safeloop.app | Out-Host
    PeerDevice shell pm grant com.safeloop.app android.permission.POST_NOTIFICATIONS
    if ($BackgroundBuddy) {
        PeerDevice shell svc power stayon true
        PeerDevice shell input keyevent KEYCODE_WAKEUP
        PeerDevice shell wm dismiss-keyguard
    }
    PeerDevice logcat -c
    $argsList = @('-s', $buddySerial, 'shell', 'am', 'instrument', '-w', '-r',
        '-e', 'class', "com.safeloop.app.MotionBuddyApiTest#$method",
        '-e', 'buddyEmail', $fixture.buddyEmail, '-e', 'buddyPassword', $fixture.buddyPassword,
        '-e', 'siteId', $fixture.siteId, '-e', 'buddyId', $fixture.buddyId, '-e', 'workerId', $fixture.workerId,
        '-e', 'serverUrl', 'http://127.0.0.1:43122')
    if ($BackgroundBuddy) { $argsList += @('-e','delivery','background') }
    $argsList += 'com.safeloop.app.test/androidx.test.runner.AndroidJUnitRunner'
    return Start-Process $adb -ArgumentList $argsList -PassThru -WindowStyle Hidden `
        -RedirectStandardOutput (Join-Path $run "$case-buddy-instrumentation.txt") `
        -RedirectStandardError (Join-Path $run "$case-buddy-adb.err")
}

New-Item -ItemType Directory -Path $avd -Force | Out-Null
if (-not (Test-Path (Join-Path $avd 'config.ini'))) {
    @('avd.ini.encoding=UTF-8', "path=$avd", 'target=android-35') |
        Set-Content -LiteralPath (Join-Path $env:ANDROID_AVD_HOME "$name.ini") -Encoding ascii
    @("avd.ini.displayname=$name", "AvdId=$name", 'abi.type=x86_64', 'hw.cpu.arch=x86_64',
      'hw.cpu.ncore=2', 'hw.ramSize=2048', 'hw.keyboard=yes', 'hw.lcd.width=720',
      'hw.lcd.height=1280', 'hw.lcd.density=320', 'hw.gpu.enabled=yes', 'hw.gpu.mode=swiftshader',
      'image.sysdir.1=system-images\android-35\default\x86_64\', 'tag.id=default',
      'tag.display=Default', 'disk.dataPartition.size=2G', 'showDeviceFrame=no') |
        Set-Content -LiteralPath (Join-Path $avd 'config.ini') -Encoding ascii
}

& $adb start-server
if ($LASTEXITCODE -ne 0) { throw 'Could not start ADB' }
$connected = & $adb devices
$ownDevice = $false
$ownBuddy = $false
try {
    if ($connected -match "^$serial\s") {
        if (-not (IsOurDevice)) { throw "$serial belongs to another device." }
        $ownDevice = $true
    } else {
        $launchArgs = @('-avd', $name, '-port', $port, '-no-window', '-no-audio',
            '-no-boot-anim', '-no-snapshot', '-feature', '-Vulkan', '-gpu', 'swiftshader',
            '-dns-server', '127.0.0.1')
        $process = Start-Process -FilePath $emulator -ArgumentList $launchArgs -WindowStyle Hidden -PassThru `
            -RedirectStandardOutput (Join-Path $stateDir "$name.out.log") `
            -RedirectStandardError (Join-Path $stateDir "$name.err.log")
        $deadline = [DateTime]::UtcNow.AddMinutes(4)
        do {
            Start-Sleep -Seconds 2
            $connected = & $adb devices
            if ($connected -match "^$serial\s+device$") {
                if (-not (IsOurDevice)) { throw "$serial belongs to another device." }
                $ownDevice = $true
                if ((Device shell getprop sys.boot_completed) -eq '1') { break }
            }
            if ($process.HasExited -and $process.ExitCode -ne 0) { throw "AVD startup failed; check $stateDir" }
        } while ([DateTime]::UtcNow -lt $deadline)
    }
    if (-not $ownDevice -or (Device shell getprop sys.boot_completed) -ne '1') {
        throw "Timed out waiting for $name; check $stateDir"
    }
    Device shell cmd connectivity airplane-mode enable
    Device shell svc wifi disable
    Device shell svc data disable
    Device shell input keyevent KEYCODE_WAKEUP
    Device shell wm dismiss-keyguard
    if ($PrepareOnly) { Write-Output "$serial ($name) ready"; return }
    if ($Buddy) {
        & $PSCommandPath -PrepareOnly -PrepareBuddy
        $ownBuddy = IsOurBuddy
        if (-not $ownBuddy) { throw 'Buddy emulator identity check failed' }
    }

    $env:ANDROID_HOME = $compileSdk
    $env:ANDROID_SDK_ROOT = $compileSdk
    & (Join-Path $PSScriptRoot 'gradlew.bat') --project-dir $PSScriptRoot --offline --no-daemon --console=plain :app:assembleDebug :app:assembleDebugAndroidTest
    if ($LASTEXITCODE -ne 0) { throw 'APK build failed' }
    Device install -r (Join-Path $PSScriptRoot 'app/build/outputs/apk/debug/app-debug.apk')
    Device install -r (Join-Path $PSScriptRoot 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk')
    if ($Buddy) {
        PeerDevice install -r (Join-Path $PSScriptRoot 'app/build/outputs/apk/debug/app-debug.apk')
        PeerDevice install -r (Join-Path $PSScriptRoot 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk')
    }
    if (-not (IsOurDevice)) { throw "Refusing to reset test data outside $name" }
    $run = Join-Path $stateDir (Get-Date -Format 'yyyyMMdd-HHmmss-fff')
    New-Item -ItemType Directory -Path $run | Out-Null
    Write-Output "Device reports: $run"
    if ($LocalApi) {
        if (-not $UsePreparedBackend) { & $backend Start }
        $backendOwned = $true
        $serverState = Join-Path $PSScriptRoot '.tmp/motion-nest'
        $fixtures = Get-Content -Raw (Join-Path $serverState 'current.json') | ConvertFrom-Json
        Get-Content (Join-Path $serverState 'active.txt') | Set-Content (Join-Path $run 'backend-run.txt')
        Device reverse tcp:43122 tcp:43122
        if ($Buddy) { PeerDevice reverse tcp:43122 tcp:43122 }
        $failures = @()
        $cases = if ($Location) { @('impact-then-still') } else { @('normal-walk','impact-then-still') }
        foreach ($case in $cases) {
            $method = if ($case -eq 'normal-walk') { 'normalWalk' } else { 'impactThenStill' }
            $fixture = $fixtures.$case
            if ($fixture.email -ne "$case@motion.test" -or $fixture.siteId -notmatch '^[a-fA-F0-9-]{36}$' -or
                $fixture.password -notmatch '^[a-fA-F0-9]{20}$') { throw "Invalid local fixture: $case" }
            Device shell pm clear com.safeloop.app
            Device shell pm grant com.safeloop.app android.permission.POST_NOTIFICATIONS
            $extra = @()
            if ($Location) {
                Device shell pm grant com.safeloop.app android.permission.ACCESS_FINE_LOCATION
                Device shell pm grant com.safeloop.app android.permission.ACCESS_COARSE_LOCATION
                Device shell cmd location set-location-enabled true
                Device emu geo fix 127.0 37.5
                # 첫 위치 전송을 기다린 뒤 재생하고, 15초 본인 확인 + 10초 수신 확인 대기가 지날 때까지 지켜본다.
                $extra = @('-e','warmupMs','14000','-e','observeMs','32000')
            }
            Device logcat -c
            $before = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
            $androidTime = [long](Device shell date '+%s%3N')
            $after = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
            "androidMs=$androidTime hostBeforeMs=$before hostAfterMs=$after" |
                Set-Content -LiteralPath (Join-Path $run "$case-clock.txt")
            $peerJob = $null
            try {
                if ($Buddy) {
                    $peerJob = StartBuddyTest $case $method $fixture
                    $deadline = [DateTime]::UtcNow.AddSeconds(55)
                    do {
                        $ready = (PeerDevice logcat -d -s MotionBuddy:I) -match "READY $case"
                        if ($ready) { break }
                        if ($peerJob.HasExited -or [DateTime]::UtcNow -ge $deadline) { throw "Buddy app never reached its ready screen for $case" }
                        Start-Sleep -Milliseconds 300
                    } while ($true)
                }
                $report = Device shell am instrument -w -r -e class "com.safeloop.app.MotionLocalApiTest#$method" -e siteId $fixture.siteId -e workerEmail $fixture.email -e workerPassword $fixture.password -e serverUrl http://127.0.0.1:43122 @extra com.safeloop.app.test/androidx.test.runner.AndroidJUnitRunner
                $report | Set-Content -LiteralPath (Join-Path $run "$case-instrumentation.txt") -Encoding UTF8
                $report
                if (-not ($report -match '^OK \(1 test\)\s*$')) { $failures += $case }
                if ($Buddy) {
                    if ($case -eq 'normal-walk') { PeerDevice shell run-as com.safeloop.app touch files/motion-worker-done }
                    if ($BackgroundBuddy -and $case -eq 'impact-then-still') {
                        $message = (& $backend LocalAlert) | ConvertFrom-Json
                        if ($message.type -ne 'incident_alert' -or $message.siteId -ne $fixture.siteId -or $message.recipientId -ne $fixture.buddyId) {
                            throw 'Buddy notification does not match the selected fixture'
                        }
                        $incident = ([guid]$message.incidentId).ToString()
                        $eventId = ([guid]$message.eventId).ToString()
                        PeerDevice shell run-as com.safeloop.app touch "files/motion-alert.$incident.$eventId"
                    }
                    if (-not $peerJob.WaitForExit(115000)) { throw "Buddy UI test timed out for $case" }
                    $peerReport = Get-Content -Encoding UTF8 -LiteralPath (Join-Path $run "$case-buddy-instrumentation.txt")
                    $peerReport | Select-String '^OK \(|FAILURES!!!'
                    if (-not ($peerReport -match '^OK \(1 test\)\s*$') -or
                        -not ($peerReport -match '^INSTRUMENTATION_CODE: -1\s*$')) { $failures += "$case buddy" }
                }
            } finally {
                if ($Buddy -and $peerJob) {
                    if (-not $peerJob.HasExited) {
                        PeerDevice shell am force-stop com.safeloop.app
                        $peerJob.WaitForExit(5000) | Out-Null
                    }
                    $buddyLog = PeerDevice logcat -d -s MotionBuddy:I AndroidRuntime:E TestRunner:E
                    $buddyLog | Set-Content -LiteralPath (Join-Path $run "$case-buddy-device.log") -Encoding UTF8
                    $buddyLog | Select-String 'MotionBuddy:'
                    if ($BackgroundBuddy) {
                        & $adb -s $buddySerial shell run-as com.safeloop.app test -s files/failed-shade.png
                        if ($LASTEXITCODE -eq 0) {
                            $encoded = PeerDevice shell run-as com.safeloop.app base64 files/failed-shade.png
                            [IO.File]::WriteAllBytes((Join-Path $run "$case-failed-shade.png"), [Convert]::FromBase64String(($encoded -join '')))
                        }
                    }
                }
                $details = Device logcat -d -s MotionLocalApi:I SafetyMotion:D AndroidRuntime:E TestRunner:E
                $details | Set-Content -LiteralPath (Join-Path $run "$case-device.log") -Encoding UTF8
                $details | Select-String 'MotionLocalApi:'
            }
        }
        if ($failures) { throw "Android tests failed: $($failures -join ', '). See $run" }
        if ($Location) { & $backend VerifyLocation } elseif ($Buddy) { & $backend VerifyBuddy } else { & $backend Verify }
        Copy-Item -LiteralPath (Join-Path $serverState 'latest-result.json') -Destination (Join-Path $run 'db-result.json')
        return
    }
    Device shell pm clear com.safeloop.app
    Device shell pm grant com.safeloop.app android.permission.POST_NOTIFICATIONS
    Device logcat -c
    try {
        $report = Device shell am instrument -w -r -e class com.safeloop.app.MotionSelfCheckTest com.safeloop.app.test/androidx.test.runner.AndroidJUnitRunner
        $report | Set-Content -LiteralPath (Join-Path $run 'instrumentation.txt') -Encoding UTF8
        $report
        if (-not ($report -match '^OK \(2 tests\)\s*$')) { throw "Device tests failed; see $run" }
    } finally {
        $details = Device logcat -d -s MotionSelfCheck:I AndroidRuntime:E TestRunner:E
        $details | Set-Content -LiteralPath (Join-Path $run 'device.log') -Encoding UTF8
        $details | Select-String 'MotionSelfCheck: .*samples='
    }
} finally {
    try {
        if ($ownBuddy -and (IsOurBuddy)) { PeerDevice emu kill }
        if ($ownDevice -and -not $PrepareOnly -and (IsOurDevice)) { Device emu kill }
    } finally {
        if ($backendOwned) { & $backend Stop }
    }
}
