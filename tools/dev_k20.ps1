param(
    [switch]$Watch,
    [string]$Serial = "",
    [switch]$NoLaunch,
    [switch]$SkipInitial
)

$ErrorActionPreference = "Continue"

$RepoRoot = Split-Path -Parent $PSScriptRoot
$AndroidDir = Join-Path $RepoRoot "android-app"
$ApkPath = Join-Path $AndroidDir "app\build\outputs\apk\debug\app-debug.apk"
$DevPkg = "com.autoproduce.waterworld.debug"
$MainActivity = "$DevPkg/com.autoproduce.waterworld.MainActivity"
$DevAccService = "$DevPkg/com.autoproduce.waterworld.AutoTouchService"

function Find-GradleBat {
    $distMatch = Get-ChildItem "C:\Users\hungs\.gradle\wrapper\dists\gradle-8.5-bin\*\gradle-8.5\bin\gradle.bat" -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($distMatch) { return $distMatch.FullName }
    $wrapper = Join-Path $AndroidDir "gradlew.bat"
    if (Test-Path $wrapper) { return $wrapper }
    $cmd = Get-Command gradle -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    throw "Khong tim thay Gradle 8.5 hoac gradlew.bat"
}

function Resolve-AdbSerial {
    param([string]$Preferred)
    if (-not [string]::IsNullOrWhiteSpace($Preferred)) {
        return $Preferred.Trim()
    }
    $lines = (& adb devices 2>$null) -split "`r?`n"
    $online = @()
    foreach ($line in $lines) {
        if ($line -match '^\s*([^\s]+)\s+device(\s|$)') {
            $online += $matches[1]
        }
    }
    if ($online.Count -eq 0) {
        throw "Khong thay thiet bi ADB nao dang online. Hay cam cap USB hoac bat ADB."
    }
    $usb = $online | Where-Object { $_ -notmatch ':' } | Select-Object -First 1
    if ($usb) { return $usb }
    return ($online | Select-Object -First 1)
}

function Try-AdbShell {
    param([string]$DevSerial, [string[]]$ShellArgs)
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $out = & adb -s $DevSerial shell @ShellArgs 2>&1
        return @{ Code = $LASTEXITCODE; Output = ($out -join "`n").Trim() }
    } finally {
        $ErrorActionPreference = $prev
    }
}

function Grant-DevPermissions {
    param([string]$DevSerial)
    $notes = @()

    $resOverlayUid = Try-AdbShell $DevSerial @("appops", "set", "--uid", $DevPkg, "SYSTEM_ALERT_WINDOW", "allow")
    $resOverlay = Try-AdbShell $DevSerial @("appops", "set", $DevPkg, "SYSTEM_ALERT_WINDOW", "allow")
    if ($resOverlayUid.Code -ne 0 -and $resOverlay.Code -ne 0) { $notes += "Overlay (appops) bi chan: $($resOverlay.Output)" }

    $resBat = Try-AdbShell $DevSerial @("dumpsys", "deviceidle", "whitelist", "+$DevPkg")
    if ($resBat.Code -ne 0) { $notes += "Battery whitelist: $($resBat.Output)" }

    $null = Try-AdbShell $DevSerial @("pm", "grant", $DevPkg, "android.permission.POST_NOTIFICATIONS")

    $curAcc = Try-AdbShell $DevSerial @("settings", "get", "secure", "enabled_accessibility_services")
    if ($curAcc.Code -eq 0) {
        $raw = $curAcc.Output
        $parts = @()
        if ($raw -and $raw -ne "null") {
            $parts = $raw.Split(':') | Where-Object { $_ -and $_.Trim() -ne "" -and $_ -ne "null" }
        }
        if ($parts -notcontains $DevAccService) {
            $parts += $DevAccService
        }
        $joined = ($parts | Select-Object -Unique) -join ":"
        $putAcc = Try-AdbShell $DevSerial @("settings", "put", "secure", "enabled_accessibility_services", $joined)
        $putEn = Try-AdbShell $DevSerial @("settings", "put", "secure", "accessibility_enabled", "1")
        if ($putAcc.Code -ne 0 -or $putEn.Code -ne 0) {
            $notes += "MIUI chan bat Tro nang tu dong qua ADB -> Vao Cai dat > Tro nang > Ung dung da tai xuong > bat 'TGN Auto DEV' 1 lan la xong."
        }
    } else {
        $notes += "Khong doc duoc enabled_accessibility_services."
    }

    return $notes
}

function Deploy-DevBuild {
    $totalSw = [System.Diagnostics.Stopwatch]::StartNew()
    $devSerial = Resolve-AdbSerial -Preferred $Serial
    $gradleBat = Find-GradleBat
    $modeLabel = if ($devSerial -notmatch ':') { "USB" } else { "Wi-Fi" }
    Write-Host ""
    Write-Host "[$(Get-Date -Format 'HH:mm:ss')] Build + Deploy -> $devSerial ($modeLabel)..." -ForegroundColor Cyan

    $buildSw = [System.Diagnostics.Stopwatch]::StartNew()
    Push-Location $AndroidDir
    try {
        & $gradleBat ":app:assembleDebug" "--daemon" "--build-cache" "--console=plain"
        $buildExit = $LASTEXITCODE
    } finally {
        Pop-Location
    }
    $buildSw.Stop()
    if ($buildExit -ne 0) {
        throw "Gradle assembleDebug loi (exit=$buildExit)."
    }

    if (-not (Test-Path $ApkPath)) {
        throw "Khong thay file APK debug tai $ApkPath"
    }

    $deploySw = [System.Diagnostics.Stopwatch]::StartNew()
    & adb -s $devSerial install -r -t -d $ApkPath
    if ($LASTEXITCODE -ne 0) {
        throw "adb install that bai (exit=$LASTEXITCODE)."
    }

    Start-Sleep -Milliseconds 1200
    $permNotes = Grant-DevPermissions -DevSerial $devSerial

    if (-not $NoLaunch) {
        & adb -s $devSerial shell am start -W -n $MainActivity
        if ($LASTEXITCODE -ne 0) {
            throw "Mo MainActivity that bai (exit=$LASTEXITCODE)."
        }
        $null = Try-AdbShell $devSerial @("appops", "set", "--uid", $DevPkg, "SYSTEM_ALERT_WINDOW", "allow")
        $null = Try-AdbShell $devSerial @("appops", "set", $DevPkg, "SYSTEM_ALERT_WINDOW", "allow")
    }
    $deploySw.Stop()
    $totalSw.Stop()

    Write-Host ("[OK] Build: {0:N2}s | Cai & mo app: {1:N2}s | Tong: {2:N2}s" -f $buildSw.Elapsed.TotalSeconds, $deploySw.Elapsed.TotalSeconds, $totalSw.Elapsed.TotalSeconds) -ForegroundColor Green
    foreach ($n in $permNotes) {
        Write-Host "[Luu y] $n" -ForegroundColor Yellow
    }
}

function Get-SourceSnapshot {
    $roots = @(
        (Join-Path $AndroidDir "app\src\main"),
        (Join-Path $AndroidDir "app\src\debug")
    )
    $map = @{}
    foreach ($r in $roots) {
        if (-not (Test-Path $r)) { continue }
        Get-ChildItem -Path $r -Recurse -File -Include *.kt,*.xml,*.kts,*.png,*.webp | ForEach-Object {
            $map[$_.FullName] = $_.LastWriteTimeUtc.Ticks
        }
    }
    $gradleFile = Join-Path $AndroidDir "app\build.gradle.kts"
    if (Test-Path $gradleFile) {
        $item = Get-Item $gradleFile
        $map[$item.FullName] = $item.LastWriteTimeUtc.Ticks
    }
    return $map
}

function Test-SnapshotChanged {
    param([hashtable]$Old, [hashtable]$New)
    if ($Old.Count -ne $New.Count) { return $true }
    foreach ($k in $New.Keys) {
        if (-not $Old.ContainsKey($k)) { return $true }
        if ($Old[$k] -ne $New[$k]) { return $true }
    }
    return $false
}

if (-not $Watch) {
    Deploy-DevBuild
    exit 0
}

if (-not $SkipInitial) {
    try {
        Deploy-DevBuild
    } catch {
        Write-Host "[Loi] $_" -ForegroundColor Red
    }
}

Write-Host ""
Write-Host "[WATCH] Dang theo doi thay doi trong app/src/main, app/src/debug, app/build.gradle.kts (Ctrl+C de dung)..." -ForegroundColor Magenta
$prevSnap = Get-SourceSnapshot
while ($true) {
    Start-Sleep -Milliseconds 400
    $currSnap = Get-SourceSnapshot
    if (Test-SnapshotChanged -Old $prevSnap -New $currSnap) {
        Start-Sleep -Milliseconds 600
        $currSnap = Get-SourceSnapshot
        $prevSnap = $currSnap
        try {
            Deploy-DevBuild
        } catch {
            Write-Host "[Loi build/deploy] $_" -ForegroundColor Red
            Write-Host "[WATCH] Sua loi va luu file lai de tu build tiep..." -ForegroundColor Yellow
        }
    }
}
