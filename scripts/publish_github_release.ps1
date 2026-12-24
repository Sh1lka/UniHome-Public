param(
    [string]$Version = "1.4.5",
    [string]$Owner = "Sh1lka",
    [string]$Repo = "UniHome-Public",
    [string]$ApkPath = "",
    [string]$ReleaseNotes = "",
    [switch]$SkipBuild
)

$ErrorActionPreference = "Stop"
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$token = $env:GITHUB_TOKEN
if ([string]::IsNullOrWhiteSpace($token)) {
    throw "Set GITHUB_TOKEN environment variable before running publish_github_release.ps1"
}

$headers = @{
    "Authorization" = "Bearer $token"
    "User-Agent"    = "UniHome-Public-Release-Publisher"
    "Accept"        = "application/vnd.github+json"
}

$repoRoot = "C:\Antigravity\UniHomePublic"
$apiBase = "https://api.github.com/repos/$Owner/$Repo"

# 1. Ensure PUBLIC repository exists (never touches private Sh1lka/UniHome!)
if ($Repo -eq "UniHome") {
    throw "SAFETY ABORT: Refusing to publish UniHomePublic into private Sh1lka/UniHome!"
}
$repoInfo = $null
try {
    $repoInfo = Invoke-RestMethod -Uri $apiBase -Headers $headers -Method Get
    Write-Output "Repo $Owner/$Repo already exists (private=$($repoInfo.private))"
} catch {
    $statusCode = $null
    try { $statusCode = [int]$_.Exception.Response.StatusCode } catch {}
    if ($statusCode -ne 404) {
        throw "GitHub API error ($statusCode) checking $Owner/$Repo : $($_.Exception.Message)"
    }
    Write-Output "Creating PUBLIC repository $Owner/$Repo..."
    $createBody = @{
        name        = $Repo
        description = "UniHome — универсальное Android-приложение умного дома (Яндекс, Mi Home, Tuya, Midea, SAURES, ONVIF, Android TV)"
        private     = $false
        auto_init   = $true
    } | ConvertTo-Json
    $repoInfo = Invoke-RestMethod -Uri "https://api.github.com/user/repos" -Headers $headers -Method Post -Body ([Text.Encoding]::UTF8.GetBytes($createBody)) -ContentType "application/json; charset=utf-8"
    Start-Sleep -Seconds 2
}

# 2. Get current HEAD commit & base tree
$defaultBranch = if ($repoInfo.default_branch) { $repoInfo.default_branch } else { "main" }
$refInfo = Invoke-RestMethod -Uri "$apiBase/git/ref/heads/$defaultBranch" -Headers $headers -Method Get
$parentSha = $refInfo.object.sha

# 3. Upload clean source files as Git blobs (strictly excluding secrets, local.properties, build artifacts, APKs)
$files = Get-ChildItem $repoRoot -Recurse -File | Where-Object {
    $_.FullName -notmatch '\\(\.gradle|build|Release|\.idea|\.git)\\' -and
    $_.Name -notmatch '^(local\.properties|.*\.apk|.*\.aab|.*\.unihome|.*\.jks|.*\.keystore)$'
}

Write-Output ("Uploading " + $files.Count + " clean source files to PUBLIC $Owner/$Repo ($defaultBranch)...")
$treeItems = New-Object System.Collections.ArrayList

foreach ($f in $files) {
    $relPath = $f.FullName.Substring($repoRoot.Length + 1).Replace('\', '/')
    $bytes = [System.IO.File]::ReadAllBytes($f.FullName)
    $b64 = [Convert]::ToBase64String($bytes)
    $blobBody = @{
        content  = $b64
        encoding = "base64"
    } | ConvertTo-Json -Compress
    $blobResp = Invoke-RestMethod -Uri "$apiBase/git/blobs" -Headers $headers -Method Post -Body ([Text.Encoding]::UTF8.GetBytes($blobBody)) -ContentType "application/json; charset=utf-8"
    $mode = if ($relPath -eq "gradlew") { "100755" } else { "100644" }
    [void]$treeItems.Add(@{
        path = $relPath
        mode = $mode
        type = "blob"
        sha  = $blobResp.sha
    })
}

# 4. Create Git tree & single clean commit
$treeBody = @{
    tree = $treeItems
} | ConvertTo-Json -Depth 4
$treeResp = Invoke-RestMethod -Uri "$apiBase/git/trees" -Headers $headers -Method Post -Body ([Text.Encoding]::UTF8.GetBytes($treeBody)) -ContentType "application/json; charset=utf-8"

$commitBody = @{
    message = "UniHome Public v$Version — universal smart home app with onboarding wizard & multi-ecosystem support"
    tree    = $treeResp.sha
    parents = @($parentSha)
} | ConvertTo-Json
$commitResp = Invoke-RestMethod -Uri "$apiBase/git/commits" -Headers $headers -Method Post -Body ([Text.Encoding]::UTF8.GetBytes($commitBody)) -ContentType "application/json; charset=utf-8"

$updateRefBody = @{
    sha   = $commitResp.sha
    force = $false
} | ConvertTo-Json
Invoke-RestMethod -Uri "$apiBase/git/refs/heads/$defaultBranch" -Headers $headers -Method Patch -Body ([Text.Encoding]::UTF8.GetBytes($updateRefBody)) -ContentType "application/json; charset=utf-8" | Out-Null
Write-Output ("Committed source tree cleanly: " + $commitResp.sha.Substring(0, 8))

# 5. Create (or update) GitHub Release v$Version with make_latest="true" and upload APK
$tag = "v$Version"
if ([string]::IsNullOrWhiteSpace($ReleaseNotes)) {
    $ReleaseNotes = @"
## UniHome $tag

- **6 экосистем в одном приложении:** Дом с Алисой, Mi Home (Global RU + China CN), Tuya Smart (QR/Sharing), SmartHome (Midea), SAURES (счётчики Т1/Т2), камеры Xiaomi C300 (P2P + быстрый PTZ) и TDSEE.
- **Семейный профиль (AES-256-GCM):** перенос всех 6 авторизаций, комнат, раскладки и камер на телефоны членов семьи в 1 клик под семейным PIN (`Связи → Семейный профиль`).
- **Автообновление:** проверка новых релизов в публичном репозитории GitHub и установка APK прямо из приложения (`Связи → Обновление UniHome`).
- **Умные карточки:** многоклавишные выключатели света, живые кВт и защита от случайного отключения на умных автоматах, заряд и статусы роботов-пылесосов, подсветка шлюзов и история дверных звонков, медиаплеер и таймер сна на колонках Алисы, ИК-пульт ТВ/приставок и настройки кондиционера.
"@
}

$releaseObj = $null
try {
    $releaseObj = Invoke-RestMethod -Uri "$apiBase/releases/tags/$tag" -Headers $headers -Method Get
    Write-Output "Release $tag already exists (id=$($releaseObj.id)), updating..."
    $patchBody = @{
        name        = "UniHome $tag"
        body        = $ReleaseNotes
        make_latest = "true"
    } | ConvertTo-Json
    $releaseObj = Invoke-RestMethod -Uri "$apiBase/releases/$($releaseObj.id)" -Headers $headers -Method Patch -Body ([Text.Encoding]::UTF8.GetBytes($patchBody)) -ContentType "application/json; charset=utf-8"
} catch {
    $relBody = @{
        tag_name         = $tag
        target_commitish = $defaultBranch
        name             = "UniHome $tag"
        body             = $ReleaseNotes
        draft            = $false
        prerelease       = $false
        make_latest      = "true"
    } | ConvertTo-Json
    $releaseObj = Invoke-RestMethod -Uri "$apiBase/releases" -Headers $headers -Method Post -Body ([Text.Encoding]::UTF8.GetBytes($relBody)) -ContentType "application/json; charset=utf-8"
    Write-Output "Created release $tag (id=$($releaseObj.id))"
}

if ([string]::IsNullOrWhiteSpace($ApkPath)) {
    $ApkPath = "$repoRoot\app\build\outputs\apk\debug\app-debug.apk"
}
if (-not (Test-Path $ApkPath)) {
    throw "APK not found at $ApkPath"
}

$apkName = "UniHome-Public-v$Version.apk"
foreach ($existingAsset in $releaseObj.assets) {
    if ($existingAsset.name -eq $apkName -or $existingAsset.name -like "*.apk") {
        Invoke-RestMethod -Uri "$apiBase/releases/assets/$($existingAsset.id)" -Headers $headers -Method Delete | Out-Null
    }
}

$uploadUrl = ($releaseObj.upload_url -replace '\{\?name,label\}$', '') + "?name=$apkName"
$uploadHeaders = @{
    "Authorization" = "Bearer $token"
    "User-Agent"    = "UniHome-Release-Publisher"
    "Accept"        = "application/vnd.github+json"
}
$apkBytes = [System.IO.File]::ReadAllBytes($ApkPath)
$assetResp = Invoke-RestMethod -Uri $uploadUrl -Headers $uploadHeaders -Method Post -Body $apkBytes -ContentType "application/vnd.android.package-archive"
Write-Output ("Uploaded APK asset: " + $assetResp.name + " (" + [Math]::Round($assetResp.size / 1MB, 2) + " MB) id=" + $assetResp.id)
Write-Output ("RELEASE_URL=" + $releaseObj.html_url)
Write-Output ("REPO_PRIVATE=" + $repoInfo.private)
