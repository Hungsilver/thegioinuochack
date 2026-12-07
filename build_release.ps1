param(
    [string]$DownloadBaseUrl = "https://h-edutech.io.vn/downloads",
    [string]$Changelog = "- Bản phát hành Release APK ký khóa cố định (cập nhật đè không mất cài đặt)`n- Tích hợp tự động cập nhật trong app (OTA) qua h-edutech.io.vn`n- Hỗ trợ Auto Hợp Nhất (Merge-2 Turbo) + Bong bóng nổi kiểu Messenger"
)

$ErrorActionPreference = "Stop"

$gradleBat = "C:\Users\hungs\.gradle\wrapper\dists\gradle-8.5-bin\5t9huq95ubn472n8rpzujfbqh\gradle-8.5\bin\gradle.bat"
if (-not (Test-Path $gradleBat)) {
    throw "Khong tim thay gradle.bat tai: $gradleBat"
}

$gradleKts = Get-Content "d:\game\android-app\app\build.gradle.kts" -Raw
$vcMatch = [regex]::Match($gradleKts, "versionCode\s*=\s*(\d+)")
$vnMatch = [regex]::Match($gradleKts, 'versionName\s*=\s*"([^"]+)"')
if (-not $vcMatch.Success -or -not $vnMatch.Success) {
    throw "Khong doc duoc versionCode / versionName tu app/build.gradle.kts"
}
$versionCode = [int]$vcMatch.Groups[1].Value
$versionName = $vnMatch.Groups[1].Value

Write-Host "Building Release APK v$versionName (build $versionCode)..."
Push-Location "d:\game\android-app"
try {
    & $gradleBat assembleRelease --no-daemon
    if ($LASTEXITCODE -ne 0) {
        throw "Gradle assembleRelease that bai (exit code $LASTEXITCODE)"
    }
} finally {
    Pop-Location
}

$builtApk = "d:\game\android-app\app\build\outputs\apk\release\app-release.apk"
if (-not (Test-Path $builtApk)) {
    throw "Khong tim thay file sau build: $builtApk"
}

$outDir = "d:\game\release"
New-Item -ItemType Directory -Force -Path $outDir | Out-Null
$apkName = "TheGioiNuocTool-v$versionName.apk"
$destApk = Join-Path $outDir $apkName
Copy-Item $builtApk $destApk -Force

$apkSigner = Get-ChildItem "D:\Android\sdk\build-tools" -Recurse -Filter "apksigner.bat" |
    Select-Object -First 1 -ExpandProperty FullName
if ($apkSigner) {
    Write-Host "Verifying APK signature..."
    & $apkSigner verify --print-certs $destApk
    if ($LASTEXITCODE -ne 0) {
        throw "apksigner verify that bai!"
    }
}

$sha256 = (Get-FileHash -Path $destApk -Algorithm SHA256).Hash.ToLower()
$sizeBytes = (Get-Item $destApk).Length
$baseTrim = $DownloadBaseUrl.TrimEnd('/')
if ($baseTrim -match "github\.com") {
    $apkUrl = "$baseTrim/v$versionName/$apkName"
} else {
    $apkUrl = "$baseTrim/$apkName"
}

$manifestObj = [ordered]@{
    versionCode = $versionCode
    versionName = $versionName
    apkUrl      = $apkUrl
    sha256      = $sha256
    sizeBytes   = $sizeBytes
    changelog   = $Changelog
    forceUpdate = $false
}
$manifestJson = $manifestObj | ConvertTo-Json -Depth 4
$versionJsonPath = Join-Path $outDir "version.json"
[System.IO.File]::WriteAllText($versionJsonPath, $manifestJson + "`n", [System.Text.UTF8Encoding]::new($false))

# Sync signed APK & manifest into web/ for Cloudflare Pages deploy
$webDownloadsDir = "d:\game\web\downloads"
New-Item -ItemType Directory -Force -Path $webDownloadsDir | Out-Null
Copy-Item $destApk (Join-Path $webDownloadsDir $apkName) -Force
[System.IO.File]::WriteAllText("d:\game\web\version.json", $manifestJson + "`n", [System.Text.UTF8Encoding]::new($false))

Write-Host ""
Write-Host "=== HOAN TAT RELEASE ==="
Write-Host "APK     : $destApk ($sizeBytes bytes)"
Write-Host "SHA-256 : $sha256"
Write-Host "Manifest: $versionJsonPath"
Write-Host "Web Sync: d:\game\web\downloads\$apkName & d:\game\web\version.json"
