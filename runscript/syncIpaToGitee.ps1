param(
    [Parameter(Mandatory = $true)]
    [string]$Tag,
    [string]$AssetName = "DengYing-unsigned.ipa",
    [string]$GiteeOwner = "han-xiaos-whisper",
    [string]$GiteeRepo = "DengYing",
    [bool]$PruneOlder = $true,
    [bool]$CreateReleaseIfMissing = $true
)

$ErrorActionPreference = "Stop"

$token = $env:GITEE_TOKEN
if ([string]::IsNullOrWhiteSpace($token)) {
    throw "Missing GITEE_TOKEN environment variable."
}

$ghCmd = Get-Command gh -ErrorAction SilentlyContinue
$ghExe = if ($ghCmd) { $ghCmd.Source } elseif (Test-Path "C:\Program Files\GitHub CLI\gh.exe") { "C:\Program Files\GitHub CLI\gh.exe" } else { $null }
if (-not $ghExe) {
    throw "GitHub CLI (gh) not found in PATH or C:\Program Files\GitHub CLI\gh.exe."
}

$tempDir = Join-Path ([System.IO.Path]::GetTempPath()) ("dengying-ipa-sync-" + [Guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Force -Path $tempDir | Out-Null
$localFile = Join-Path $tempDir $AssetName

try {
    Write-Output "Downloading $AssetName from GitHub Release $Tag ..."
    & $ghExe release download $Tag --pattern $AssetName --dir $tempDir --clobber
    if ($LASTEXITCODE -ne 0 -or -not (Test-Path $localFile)) {
        throw "Failed to download $AssetName from GitHub Release $Tag"
    }

    $fi = Get-Item $localFile
    $sha = (Get-FileHash $localFile -Algorithm SHA256).Hash.ToLower()
    Write-Output "LOCAL_ASSET: name=$AssetName size=$($fi.Length) sha256=$sha"

    $apiBase = "https://gitee.com/api/v5/repos/$GiteeOwner/$GiteeRepo/releases"
    $releases = Invoke-RestMethod -Method Get -Uri "${apiBase}?access_token=${token}&per_page=100"
    $rel = $releases | Where-Object { $_.tag_name -eq $Tag } | Select-Object -First 1
    if (-not $rel) {
        if (-not $CreateReleaseIfMissing) {
            throw "Gitee release $Tag not found. Create the Gitee release first."
        }
        $repoRoot = Split-Path -Parent $PSScriptRoot
        $notesPath = Join-Path $repoRoot ".github\release-notes\$Tag.md"
        if (Test-Path $notesPath) {
            $body = (Get-Content -Path $notesPath -Raw -Encoding UTF8).Trim()
            $firstLine = ($body -split "`r?`n" | Where-Object { -not [string]::IsNullOrWhiteSpace($_) } | Select-Object -First 1)
            $relName = if ($firstLine) { $firstLine.Trim() } else { "DengYing $Tag" }
        } else {
            $relName = "DengYing $Tag"
            $body = "Release $Tag"
        }
        $createPayload = @{
            access_token     = $token
            tag_name         = $Tag
            name             = $relName
            body             = $body
            target_commitish = "main"
        } | ConvertTo-Json -Compress
        $createBytes = [System.Text.Encoding]::UTF8.GetBytes($createPayload)
        Write-Output "Creating Gitee Release $Tag ($relName) ..."
        $rel = Invoke-RestMethod -Method Post -Uri $apiBase -ContentType "application/json; charset=utf-8" -Body $createBytes
        if (-not $rel -or -not $rel.id) {
            throw "Failed to create Gitee release $Tag"
        }
    }
    $relId = $rel.id

    $existingAtts = Invoke-RestMethod -Method Get -Uri "${apiBase}/${relId}/attach_files?access_token=${token}"
    foreach ($dup in ($existingAtts | Where-Object { $_.name -eq $AssetName })) {
        Invoke-RestMethod -Method Delete -Uri "${apiBase}/${relId}/attach_files/$($dup.id)?access_token=${token}" | Out-Null
    }

    Write-Output "Uploading $AssetName to Gitee Release $Tag (id=$relId) ..."
    $resp = & curl.exe -4 -sS -w "`nHTTP:%{http_code}" --http1.1 -H "Expect:" -X POST "${apiBase}/${relId}/attach_files" -F "access_token=$token" -F "file=@$localFile"
    $httpLine = ($resp -split "`n" | Select-Object -Last 1)
    Write-Output "UPLOAD_RESULT: $httpLine"
    if ($httpLine -notmatch "HTTP:20[01]") {
        Write-Output ($resp -replace [regex]::Escape($token), "***")
        throw "Gitee upload failed for $AssetName"
    }

    $finalAtts = Invoke-RestMethod -Method Get -Uri "${apiBase}/${relId}/attach_files?access_token=${token}"
    $uploaded = $finalAtts | Where-Object { $_.name -eq $AssetName } | Select-Object -First 1
    if (-not $uploaded -or [long]$uploaded.size -ne $fi.Length) {
        throw "Gitee asset verification mismatch: expected $($fi.Length), got $($uploaded.size)"
    }
    Write-Output "VERIFIED_GITEE_ASSET: id=$($uploaded.id) name=$($uploaded.name) size=$($uploaded.size)"

    if ($PruneOlder) {
        $latestReleases = Invoke-RestMethod -Method Get -Uri "${apiBase}?access_token=${token}&per_page=100"
        $hasKeep = @($latestReleases | Where-Object { $_.tag_name -eq $Tag }).Count -gt 0
        if ($hasKeep) {
            $oldReleases = @($latestReleases | Where-Object { $_.tag_name -ne $Tag -and $_.id })
            $deleted = 0
            foreach ($old in $oldReleases) {
                try {
                    Invoke-RestMethod -Method Delete -Uri "${apiBase}/$($old.id)?access_token=${token}" | Out-Null
                    $deleted++
                    Write-Output "PRUNED_OLD_GITEE_RELEASE: tag=$($old.tag_name) id=$($old.id)"
                } catch {
                    $safeMsg = ($_.Exception.Message) -replace [regex]::Escape($token), "***"
                    Write-Warning "Failed to delete old Gitee release tag=$($old.tag_name) id=$($old.id): $safeMsg"
                }
            }
            Write-Output "PRUNED_OLD_GITEE_RELEASES: deleted=$deleted kept=$Tag"
        } else {
            Write-Warning "Skip pruning older Gitee releases: keep tag $Tag not found in refreshed list."
        }
    }
}
finally {
    if (Test-Path $tempDir) {
        Remove-Item -Recurse -Force $tempDir
        Write-Output "CLEANED_TEMP: $tempDir"
    }
}
