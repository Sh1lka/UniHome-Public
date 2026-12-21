param(
    [switch]$Install
)

$ErrorActionPreference = "Stop"
$jdk = (Get-ChildItem "C:\Program Files\Microsoft\jdk-17*" -ErrorAction SilentlyContinue | Select-Object -First 1).FullName
if (-not $jdk) { throw "JDK 17 not found in C:\Program Files\Microsoft" }
$env:JAVA_HOME = $jdk
$env:ANDROID_HOME = "C:\Android\Sdk"
$env:PATH = "$jdk\bin;$env:PATH"

Push-Location (Split-Path -Parent $PSScriptRoot)
try {
    & .\gradlew.bat assembleDebug --no-daemon
    if ($LASTEXITCODE -ne 0) { throw "Gradle build failed" }

    New-Item -ItemType Directory -Force -Path ".\Release" | Out-Null
    Copy-Item ".\app\build\outputs\apk\debug\app-debug.apk" ".\Release\UniHome-latest.apk" -Force
    Write-Host "APK built: Release\UniHome-latest.apk" -ForegroundColor Green

    if ($Install) {
        $adb = Get-Command adb -ErrorAction SilentlyContinue | Select-Object -ExpandProperty Source
        if (-not $adb) {
            $adb = "C:\Android\Sdk\platform-tools\adb.exe"
        }
        if (Test-Path $adb) {
            & $adb install -r ".\Release\UniHome-latest.apk"
        } else {
            Write-Warning "adb.exe not found in PATH or C:\Android\Sdk\platform-tools"
        }
    }
} finally {
    Pop-Location
}
