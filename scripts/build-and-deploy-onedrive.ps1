<#
.SYNOPSIS
    Mandatory GigCompanion Android build, version-bump, OneDrive archive, and Cloudflare R2 `/download` publisher.

.DESCRIPTION
    1. Reads `versionName` and `versionCode` from `app/build.gradle.kts` and increments `versionCode` by +1.
    2. Syncs cross-repo version files in `~/gigcompanion` via `npm run version:sync`.
    3. Runs `.\gradlew.bat testDebugUnitTest assembleDebug` and aborts immediately on any failure.
    4. Ensures `C:\Users\rhett\OneDrive\GigCompanion-Builds\Archive\` exists, moves any existing root `.apk`
       files into `Archive\`, and copies `app\build\outputs\apk\debug\app-debug.apk` to
       `C:\Users\rhett\OneDrive\GigCompanion-Builds\GigCompanion-v<versionName>-b<versionCode>-debug.apk`.
    5. Rotates any previous APK from Cloudflare R2 `latest/` to `archive/` and uploads the new versioned APK
       to R2 `latest/` via `wrangler r2 object put --remote`.
    6. Optionally posts a Discord release embed to `$env:DISCORD_BUILDS_WEBHOOK_URL` after R2 upload succeeds
       (skips gracefully if the env var is not set; keep distinct from the bot's polling channel to avoid duplicates).
    7. Prints the new live OneDrive path, confirms `Archive\` contents, and confirms the live `/download` status.
#>
[CmdletBinding()]
param(
    [string]$OneDriveDir = "C:\Users\rhett\OneDrive\GigCompanion-Builds",
    [string]$R2Bucket = "gigcompanion-builds",
    [string]$DownloadBaseUrl = "https://thegigcompanion.app",
    [string]$WebRepoWslPath = "~/gigcompanion",
    [string]$ReleaseNotes = "",
    [switch]$SkipR2,
    [switch]$SkipBump
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

$RepoRoot = Split-Path -Parent $PSScriptRoot
$GradleFile = Join-Path $RepoRoot "app\build.gradle.kts"
$DebugApkSource = Join-Path $RepoRoot "app\build\outputs\apk\debug\app-debug.apk"
$ArchiveDir = Join-Path $OneDriveDir "Archive"
$LatestMarkerFile = Join-Path $OneDriveDir ".r2-latest-apk"

if (-not (Test-Path -LiteralPath $GradleFile)) {
    throw "Could not find app/build.gradle.kts at $GradleFile"
}

function Convert-WindowsPathToWsl {
    param([Parameter(Mandatory = $true)][string]$WinPath)
    $full = [System.IO.Path]::GetFullPath($WinPath)
    if ($full -match '^([A-Za-z]):\\(.*)$') {
        $drive = $Matches[1].ToLowerInvariant()
        $rest = $Matches[2] -replace '\\', '/'
        return "/mnt/$drive/$rest"
    }
    return $full -replace '\\', '/'
}

function Invoke-Wrangler {
    param([Parameter(Mandatory = $true)][string]$WranglerArgs)
    $prevEap = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $useLocalWrangler = $null -ne (Get-Command wrangler -ErrorAction SilentlyContinue)
        if ($useLocalWrangler) {
            $cmdOutput = & cmd /c "wrangler $WranglerArgs 2>&1"
            return @{
                ExitCode = $LASTEXITCODE
                Output   = (($cmdOutput | ForEach-Object { "$_" }) -join "`n")
            }
        }
        $bashCmd = "cd $WebRepoWslPath && npx wrangler $WranglerArgs"
        $wslOutput = & wsl bash -lc $bashCmd 2>&1
        return @{
            ExitCode = $LASTEXITCODE
            Output   = (($wslOutput | ForEach-Object { "$_" }) -join "`n")
        }
    } finally {
        $ErrorActionPreference = $prevEap
    }
}

# --- Step 1: Read & Increment versionCode in app/build.gradle.kts ---
Write-Host ""
Write-Host "==> [1/5] Reading and incrementing versionCode in app/build.gradle.kts..." -ForegroundColor Cyan
$gradleContent = [System.IO.File]::ReadAllText($GradleFile)

$versionNameMatch = [regex]::Match($gradleContent, 'versionName\s*=\s*"([^"]+)"')
$versionCodeMatch = [regex]::Match($gradleContent, 'versionCode\s*=\s*(\d+)')
if (-not $versionNameMatch.Success -or -not $versionCodeMatch.Success) {
    throw "Failed to parse versionName or versionCode from $GradleFile"
}

$versionName = $versionNameMatch.Groups[1].Value.Trim()
$oldVersionCode = [int]$versionCodeMatch.Groups[1].Value
$newVersionCode = if ($SkipBump) { $oldVersionCode } else { $oldVersionCode + 1 }

if (-not $SkipBump) {
    $updatedGradle = [regex]::Replace(
        $gradleContent,
        '(versionCode\s*=\s*)\d+',
        "`${1}$newVersionCode",
        1
    )
    [System.IO.File]::WriteAllText($GradleFile, $updatedGradle, (New-Object System.Text.UTF8Encoding($false)))
    Write-Host "    Version bumped: v$versionName (Build $oldVersionCode -> Build $newVersionCode)" -ForegroundColor Green
} else {
    Write-Host "    Version held (-SkipBump): v$versionName (Build $newVersionCode)" -ForegroundColor Yellow
}

# Sync cross-repo version files in ~/gigcompanion if WSL is available
if ($null -ne (Get-Command wsl -ErrorAction SilentlyContinue)) {
    Write-Host "    Syncing cross-repo version files via npm run version:sync..." -ForegroundColor DarkGray
    $syncOut = & wsl bash -lc "cd $WebRepoWslPath && npm run version:sync -- $versionName $newVersionCode" 2>&1
    if ($LASTEXITCODE -eq 0) {
        Write-Host "    Cross-repo version sync OK (v$versionName Build $newVersionCode)." -ForegroundColor DarkGray
    } else {
        Write-Warning "Cross-repo version:sync returned exit code $LASTEXITCODE (continuing Android build):`n$($syncOut -join "`n")"
    }
}

# --- Step 2: Run Gradle Unit Tests & Assemble Debug APK ---
Write-Host ""
Write-Host "==> [2/5] Running .\gradlew.bat testDebugUnitTest assembleDebug..." -ForegroundColor Cyan
Push-Location $RepoRoot
try {
    & .\gradlew.bat testDebugUnitTest assembleDebug
    if ($LASTEXITCODE -ne 0) {
        throw "Gradle testDebugUnitTest assembleDebug failed with exit code $LASTEXITCODE."
    }
} finally {
    Pop-Location
}

if (-not (Test-Path -LiteralPath $DebugApkSource)) {
    throw "Expected debug APK was not produced at $DebugApkSource"
}

# --- Step 3: Archive Existing Root OneDrive APKs & Copy New Versioned APK ---
Write-Host ""
Write-Host "==> [3/5] Archiving old OneDrive root APKs and publishing new build..." -ForegroundColor Cyan
New-Item -ItemType Directory -Force -Path $OneDriveDir | Out-Null
New-Item -ItemType Directory -Force -Path $ArchiveDir | Out-Null

$apkFileName = "GigCompanion-v$versionName-b$newVersionCode-debug.apk"
$destApkPath = Join-Path $OneDriveDir $apkFileName

$existingRootApks = @(Get-ChildItem -Path $OneDriveDir -Filter "*.apk" -File -ErrorAction SilentlyContinue | Where-Object { $_.Name -ne $apkFileName })
$movedCount = 0
foreach ($oldApk in $existingRootApks) {
    $archiveDest = Join-Path $ArchiveDir $oldApk.Name
    Move-Item -LiteralPath $oldApk.FullName -Destination $archiveDest -Force
    $movedCount += 1
}
Write-Host "    Moved $movedCount existing root APK(s) into $ArchiveDir" -ForegroundColor DarkGray

Copy-Item -LiteralPath $DebugApkSource -Destination $destApkPath -Force
$publishedApk = Get-Item -LiteralPath $destApkPath
$sizeMb = [math]::Round($publishedApk.Length / 1MB, 2)
Write-Host "    Live OneDrive APK: $($publishedApk.FullName) ($sizeMb MB)" -ForegroundColor Green

# --- Step 4: Rotate R2 latest/ -> archive/ & Upload New APK ---
Write-Host ""
Write-Host "==> [4/5] Publishing APK to Cloudflare R2 bucket '$R2Bucket'..." -ForegroundColor Cyan
$r2Published = $false
$r2StatusMessage = "Skipped (-SkipR2)"

if (-not $SkipR2) {
    # Discover any current latest/ APK via live /download/manifest.json (fallback to local marker)
    $previousR2LatestName = $null
    try {
        $manifestResp = Invoke-RestMethod -Uri "$DownloadBaseUrl/download/manifest.json" -Method Get -TimeoutSec 10
        if ($null -ne $manifestResp.latest -and -not [string]::IsNullOrWhiteSpace($manifestResp.latest.filename)) {
            $previousR2LatestName = [string]$manifestResp.latest.filename
        }
    } catch {
        # Fallback to local marker if offline or manifest not yet live
    }
    if ([string]::IsNullOrWhiteSpace($previousR2LatestName) -and (Test-Path -LiteralPath $LatestMarkerFile)) {
        $previousR2LatestName = (Get-Content -LiteralPath $LatestMarkerFile -Raw).Trim()
    }

    # Rotate previous latest/<old> -> archive/<old> before uploading new latest/<apkFileName>
    if (-not [string]::IsNullOrWhiteSpace($previousR2LatestName) -and $previousR2LatestName -ne $apkFileName) {
        Write-Host "    Rotating previous R2 latest/$previousR2LatestName -> archive/$previousR2LatestName..." -ForegroundColor DarkGray
        $localArchivedCopy = Join-Path $ArchiveDir $previousR2LatestName
        $tempOldCopy = $null
        $sourceForArchive = $null

        if (Test-Path -LiteralPath $localArchivedCopy) {
            $sourceForArchive = $localArchivedCopy
        } else {
            $tempOldCopy = Join-Path ([System.IO.Path]::GetTempPath()) $previousR2LatestName
            $tempWsl = Convert-WindowsPathToWsl $tempOldCopy
            $getRes = Invoke-Wrangler "r2 object get `"$R2Bucket/latest/$previousR2LatestName`" --file=`"$tempWsl`" --remote"
            if ($getRes.ExitCode -eq 0 -and (Test-Path -LiteralPath $tempOldCopy)) {
                $sourceForArchive = $tempOldCopy
            }
        }

        if ($null -ne $sourceForArchive) {
            $archiveSrcWsl = Convert-WindowsPathToWsl $sourceForArchive
            $putArchiveRes = Invoke-Wrangler "r2 object put `"$R2Bucket/archive/$previousR2LatestName`" --file=`"$archiveSrcWsl`" --content-type=`"application/vnd.android.package-archive`" --remote"
            if ($putArchiveRes.ExitCode -eq 0) {
                $null = Invoke-Wrangler "r2 object delete `"$R2Bucket/latest/$previousR2LatestName`" --remote"
                Write-Host "    Rotated $previousR2LatestName to R2 archive/." -ForegroundColor DarkGray
            } else {
                Write-Warning "Failed to upload rotated archive/$previousR2LatestName to R2: $($putArchiveRes.Output)"
            }
        }
        if ($null -ne $tempOldCopy -and (Test-Path -LiteralPath $tempOldCopy)) {
            Remove-Item -LiteralPath $tempOldCopy -Force -ErrorAction SilentlyContinue
        }
    }

    # Upload new APK to R2 latest/<apkFileName>
    $destWslPath = Convert-WindowsPathToWsl $destApkPath
    $putLatestRes = Invoke-Wrangler "r2 object put `"$R2Bucket/latest/$apkFileName`" --file=`"$destWslPath`" --content-type=`"application/vnd.android.package-archive`" --remote"
    if ($putLatestRes.ExitCode -eq 0) {
        [System.IO.File]::WriteAllText($LatestMarkerFile, $apkFileName, (New-Object System.Text.UTF8Encoding($false)))
        $r2Published = $true
        $r2StatusMessage = "Uploaded r2://$R2Bucket/latest/$apkFileName"
        Write-Host "    $r2StatusMessage" -ForegroundColor Green

        # Upload lightweight latest/latest.json manifest alongside the APK in R2
        $resolvedNotes = if (-not [string]::IsNullOrWhiteSpace($ReleaseNotes)) {
            $ReleaseNotes.Trim()
        } else {
            "GigCompanion Android v$versionName (Build $newVersionCode)"
        }
        $latestJsonObj = [ordered]@{
            build       = $newVersionCode
            versionName = "$versionName-beta.$newVersionCode"
            apkUrl      = "$DownloadBaseUrl/download"
            releasedAt  = (Get-Date).ToUniversalTime().ToString("yyyy-MM-ddTHH:mm:ss.fffZ")
            notes       = $resolvedNotes
        }
        $tempLatestJson = Join-Path ([System.IO.Path]::GetTempPath()) "gigcompanion-latest-beta.json"
        [System.IO.File]::WriteAllText(
            $tempLatestJson,
            ($latestJsonObj | ConvertTo-Json -Depth 3),
            (New-Object System.Text.UTF8Encoding($false))
        )
        $tempLatestWsl = Convert-WindowsPathToWsl $tempLatestJson
        $putJsonRes = Invoke-Wrangler "r2 object put `"$R2Bucket/latest/latest.json`" --file=`"$tempLatestWsl`" --content-type=`"application/json; charset=utf-8`" --remote"
        Remove-Item -LiteralPath $tempLatestJson -Force -ErrorAction SilentlyContinue
        if ($putJsonRes.ExitCode -eq 0) {
            Write-Host "    Uploaded r2://$R2Bucket/latest/latest.json (build $newVersionCode)" -ForegroundColor Green
        } else {
            Write-Warning "Failed to upload latest/latest.json to R2 (non-fatal): $($putJsonRes.Output)"
        }
    } elseif ($putLatestRes.Output -match '10042|Please enable R2|403: Forbidden') {
        $r2StatusMessage = "BLOCKED — Cloudflare R2 is not enabled or bucket '$R2Bucket' does not exist yet on this account. Enable R2 in Cloudflare Dashboard, run 'npx wrangler r2 bucket create $R2Bucket', uncomment BUILDS_BUCKET in wrangler.jsonc, deploy Worker, and re-run."
        Write-Warning $r2StatusMessage
    } else {
        $r2StatusMessage = "FAILED (exit $($putLatestRes.ExitCode)): $($putLatestRes.Output)"
        Write-Warning "R2 upload failed: $r2StatusMessage"
    }
}

# --- Step 5: Confirmation Summary ---
Write-Host ""
Write-Host "==> [5/5] Delivery Confirmation" -ForegroundColor Cyan
$archivedApks = @(Get-ChildItem -Path $ArchiveDir -Filter "*.apk" -File -ErrorAction SilentlyContinue | Sort-Object LastWriteTime -Descending)
Write-Host "    Live OneDrive APK : $($publishedApk.FullName) ($sizeMb MB)" -ForegroundColor Green
Write-Host "    Archive Folder    : $ArchiveDir ($($archivedApks.Count) archived APK(s))" -ForegroundColor White
$archivedApks | Select-Object -First 5 | ForEach-Object {
    $mb = [math]::Round($_.Length / 1MB, 2)
    Write-Host "      - $($_.Name) ($mb MB)" -ForegroundColor DarkGray
}
if ($archivedApks.Count -gt 5) {
    Write-Host "      ... and $($archivedApks.Count - 5) more" -ForegroundColor DarkGray
}

# Confirm live /download endpoint
$liveManifest = $null
try {
    $liveManifest = Invoke-RestMethod -Uri "$DownloadBaseUrl/download/manifest.json" -Method Get -TimeoutSec 10
    if ($liveManifest.r2_bound -and $null -ne $liveManifest.latest) {
        Write-Host "    Live R2 /download : $DownloadBaseUrl/download -> latest/$($liveManifest.latest.filename) ($($liveManifest.archive.Count) archived)" -ForegroundColor Green
    } else {
        Write-Host "    Live /download    : $DownloadBaseUrl/download (r2_bound=$($liveManifest.r2_bound); $r2StatusMessage)" -ForegroundColor Yellow
    }
} catch {
    Write-Host "    Live /download    : $DownloadBaseUrl/download (manifest check skipped: $($_.Exception.Message); $r2StatusMessage)" -ForegroundColor Yellow
}

# Optional instant Discord build webhook notification (only after R2 upload succeeds)
$webhookUrl = $env:DISCORD_BUILDS_WEBHOOK_URL
if ([string]::IsNullOrWhiteSpace($webhookUrl)) {
    Write-Host "    Discord Webhook   : Skipped (DISCORD_BUILDS_WEBHOOK_URL not set)" -ForegroundColor DarkGray
} elseif (-not $r2Published) {
    Write-Host "    Discord Webhook   : Skipped (R2 upload did not run or did not succeed)" -ForegroundColor DarkGray
} else {
    $directApkUrl = if ($null -ne $liveManifest -and $null -ne $liveManifest.latest -and -not [string]::IsNullOrWhiteSpace($liveManifest.latest.downloadPath)) {
        "$DownloadBaseUrl$($liveManifest.latest.downloadPath)"
    } else {
        "$DownloadBaseUrl/download/latest/$([System.Uri]::EscapeDataString($apkFileName))"
    }
    $uploadedLabel = if ($null -ne $liveManifest -and $null -ne $liveManifest.latest -and -not [string]::IsNullOrWhiteSpace($liveManifest.latest.uploadedDateLabel)) {
        [string]$liveManifest.latest.uploadedDateLabel
    } else {
        (Get-Date).ToUniversalTime().ToString("yyyy-MM-dd HH:mm 'UTC'")
    }
    $embedPayload = @{
        username = "GigCompanion Releases"
        embeds   = @(
            @{
                title       = "GigCompanion Android v$versionName (Build $newVersionCode)"
                url         = "$DownloadBaseUrl/download"
                description = "A new Android beta build is live on Cloudflare R2 and ready to install."
                color       = 1096065
                fields      = @(
                    @{ name = "Version"; value = "v$versionName"; inline = $true },
                    @{ name = "Build"; value = "#$newVersionCode"; inline = $true },
                    @{ name = "Size"; value = "$sizeMb MB"; inline = $true },
                    @{ name = "Uploaded"; value = $uploadedLabel; inline = $false },
                    @{ name = "Direct APK"; value = "[$apkFileName]($directApkUrl)"; inline = $false },
                    @{ name = "Downloads Page"; value = "$DownloadBaseUrl/download"; inline = $false }
                )
                footer      = @{ text = "GigCompanion R2 Release Pipeline ($R2Bucket)" }
                timestamp   = (Get-Date).ToUniversalTime().ToString("o")
            }
        )
    } | ConvertTo-Json -Depth 6

    try {
        $null = Invoke-RestMethod -Uri $webhookUrl.Trim() -Method Post -ContentType "application/json; charset=utf-8" -Body ([System.Text.Encoding]::UTF8.GetBytes($embedPayload)) -TimeoutSec 15
        Write-Host "    Discord Webhook   : Sent release embed for v$versionName (Build $newVersionCode)" -ForegroundColor Green
    } catch {
        Write-Warning "Discord webhook POST failed (non-fatal; APK is already live): $($_.Exception.Message)"
    }
}

Write-Host ""
if ($r2Published) {
    Write-Host "DONE — Built, tested, archived to OneDrive, and published to R2: $apkFileName" -ForegroundColor Green
} else {
    Write-Host "DONE (OneDrive ready; R2 pending activation) — Built, tested, and published to OneDrive: $apkFileName" -ForegroundColor Yellow
}
