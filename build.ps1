<#
.SYNOPSIS
  Builds SMART_IPTV_MULTIPLAYER.apk on Windows (Android Studio JDK + SDK).

.DESCRIPTION
  1. Checks JDK 17+ and the Android SDK (ANDROID_HOME / local.properties)
  2. Validates database/*.json (needs Python 3, optional)
  3. Runs unit tests and lint (unless -SkipTests)
  4. Builds the release APK and copies it to dist\SMART_IPTV_MULTIPLAYER.apk

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File .\build.ps1
.EXAMPLE
  .\build.ps1 -SkipTests -Debug
#>
param([switch]$SkipTests, [switch]$DebugBuild)

$ErrorActionPreference = "Stop"
Set-Location -Path $PSScriptRoot
function Step($m) { Write-Host "`n==> $m" -ForegroundColor Cyan }

Step "Checking tools"
$java = Get-Command java -ErrorAction SilentlyContinue
if (-not $java -and -not $env:JAVA_HOME) {
    $studioJbr = "$env:ProgramFiles\Android\Android Studio\jbr"
    if (Test-Path $studioJbr) { $env:JAVA_HOME = $studioJbr } else { throw "JDK 17+ not found. Install Android Studio or set JAVA_HOME." }
}
if (-not $env:ANDROID_HOME -and -not (Test-Path "local.properties")) {
    $sdk = "$env:LOCALAPPDATA\Android\Sdk"
    if (Test-Path $sdk) { "sdk.dir=$($sdk -replace '\\','\\')" | Out-File -Encoding ascii local.properties }
    else { throw "Android SDK not found. Install it with Android Studio or set ANDROID_HOME." }
}

if (Get-Command python -ErrorAction SilentlyContinue) {
    Step "Validating channel database"
    python scripts/validate_db.py
    if ($LASTEXITCODE -ne 0) { throw "database validation failed" }
}

if (-not $SkipTests) {
    Step "Unit tests + lint"
    .\gradlew.bat --no-daemon testDebugUnitTest lintRelease
    if ($LASTEXITCODE -ne 0) { throw "tests or lint failed" }
}

$task = if ($DebugBuild) { "assembleDebug" } else { "assembleRelease" }
Step "Building ($task)"
.\gradlew.bat --no-daemon $task
if ($LASTEXITCODE -ne 0) { throw "build failed" }

New-Item -ItemType Directory -Force -Path dist | Out-Null
$src = if ($DebugBuild) { "app\build\outputs\apk\debug\app-debug.apk" } else { "app\build\outputs\apk\release\app-release.apk" }
Copy-Item $src "dist\SMART_IPTV_MULTIPLAYER.apk" -Force
if (-not (Test-Path key.properties)) { Write-Warning "key.properties not found: APK is signed with the DEBUG key (fine for personal use)." }
$apk = Get-Item "dist\SMART_IPTV_MULTIPLAYER.apk"
Write-Host "`nDONE: $($apk.FullName) ($([math]::Round($apk.Length / 1MB, 1)) MB)" -ForegroundColor Green
Write-Host "Install: adb connect <TV-IP>:5555 ; adb install -r dist\SMART_IPTV_MULTIPLAYER.apk"
