param(
    [Parameter(Mandatory = $true)]
    [string]$Tag,
    [string]$AssetName = "DengYing-unsigned.ipa",
    [string]$GiteeOwner = "han-xiaos-whisper",
    [string]$GiteeRepo = "DengYing"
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
    Write-Output "LOCAL_IPA: size=$($fi.Length) sha256=$sha"

    $apiBase = "https://gitee.com/api/v5/repos/$GiteeOwner/$GiteeRepo/releases"
    $releases = Invoke-RestMethod -Method Get -Uri "${apiBase}?access_token=${token}&per_page=100"
    $rel = $releases | Where-Object { $_.tag_name -eq $Tag } | Select-Object -First 1
    if (-not $rel) {
        throw "Gitee release $Tag not found. Create the Gitee release first."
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
        Write-Output $resp
        throw "Gitee upload failed for $AssetName"
    }

    $finalAtts = Invoke-RestMethod -Method Get -Uri "${apiBase}/${relId}/attach_files?access_token=${token}"
    $uploaded = $finalAtts | Where-Object { $_.name -eq $AssetName } | Select-Object -First 1
    if (-not $uploaded -or [long]$uploaded.size -ne $fi.Length) {
        throw "Gitee asset verification mismatch: expected $($fi.Length), got $($uploaded.size)"
    }
    Write-Output "VERIFIED_GITEE_ASSET: id=$($uploaded.id) name=$($uploaded.name) size=$($uploaded.size)"
}
finally {
    if (Test-Path $tempDir) {
        Remove-Item -Recurse -Force $tempDir
        Write-Output "CLEANED_TEMP: $tempDir"
    }
}
