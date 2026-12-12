<#
.SYNOPSIS
    把 Apple 平台库（ios_arm64 / ios_x64 / ios_simulator_arm64）补进 CPF 的
    Windows-host Kotlin/Native 发行包，使 Windows 上可以编译 iOS klib。

.DESCRIPTION
    CPF 毕昇版 KGP 的 Windows host 发行包只带 android / linux / mingw / ohos
    的平台库（klib/platform 下没有 ios_* 目录），所以 :shared:compileKotlinIos* / :ui:compileKotlinIos*
    会报 `Unresolved reference 'platform'` / `Cannot access class 'UIViewController'`。
    它的 macOS host 发行包是完整的（Apple + ohos 全都有），因此这个问题只在
    Windows 上出现。

    本脚本从同版本 CPF 毕昇 macOS 发行包（`maven.eazytec-cloud.com`）提取 Apple 平台库
    （仅 `klib/platform/ios_*`，不触碰鸿蒙平台库与编译器二进制），仅用于 Windows 侧的
    iOS klib 编译验证；若本机已有 `-SourceDist` 则直接本地复制。framework link、Xcode 构建、
    模拟器与真机运行仍然只能在 macOS 上做，这一点不受本脚本影响。

.PARAMETER CpfDist
    CPF 的 Kotlin/Native 发行包目录，默认自动选 ~/.konan 下最新的
    kotlin-native-prebuilt-windows-x86_64-2.2.21-* 目录。

.PARAMETER SourceDist
    可选：提供 Apple 平台库的同版本 CPF 发行包目录（不传时优先检查本机已有目录，
    仍缺失时自动从 CPF 仓库下载同版本 macOS 发行包并仅提取 `klib/platform/ios_*`）。

.EXAMPLE
    ./runscript/prepareApplePlatformLibs.ps1
    ./runscript/prepareApplePlatformLibs.ps1 -SourceDist "$env:USERPROFILE\.konan\kotlin-native-prebuilt-macos-aarch64-2.2.21-1.2.0"
#>
[CmdletBinding()]
param(
    [string]$CpfDist,
    [string]$SourceDist
)

$ErrorActionPreference = 'Stop'

$targets = @('ios_arm64', 'ios_x64', 'ios_simulator_arm64')
$konanRoot = Join-Path $env:USERPROFILE '.konan'

if (-not (Test-Path $konanRoot)) {
    throw "找不到 $konanRoot，先跑一次 Gradle 构建让它下载 Kotlin/Native 发行包。"
}

function Get-PlatformDir([string]$Dist) {
    return (Join-Path $Dist 'klib\platform')
}

# --- 目标：CPF 的 windows host 发行包 ---
if (-not $CpfDist) {
    $candidates = Get-ChildItem $konanRoot -Directory |
        Where-Object { $_.Name -like 'kotlin-native-prebuilt-windows-x86_64-2.2.21-*' } |
        Sort-Object Name -Descending
    if (-not $candidates) {
        throw "在 $konanRoot 下没找到 CPF 的 2.2.21-* 发行包，先跑一次 ./gradlew :app:assembleDebug。"
    }
    $CpfDist = $candidates[0].FullName
}
if (-not (Test-Path (Get-PlatformDir $CpfDist))) {
    throw "$CpfDist 不是有效的 Kotlin/Native 发行包目录。"
}

$dstPlatform = Get-PlatformDir $CpfDist
$missing = @($targets | Where-Object { -not (Test-Path (Join-Path $dstPlatform $_)) })
if ($missing.Count -eq 0) {
    Write-Host "CPF  发行包: $CpfDist"
    Write-Host "完成：复制 0 项，保留 $($targets.Count) 项（ios_* 平台库已齐全）。"
    Write-Host "验证：JAVA_HOME=... ./gradlew :shared:compileKotlinIosArm64 :ui:compileKotlinIosArm64"
    exit 0
}

# --- 来源：优先本机同版本 CPF 发行包，否则从 CPF 仓库下载同版本 macOS 包 ---
$tempDir = $null
try {
    if (-not $SourceDist) {
        $cpfVer = (Split-Path $CpfDist -Leaf) -replace '^kotlin-native-prebuilt-windows-x86_64-', ''
        $usable = Get-ChildItem $konanRoot -Directory |
            Where-Object { $_.Name -like "kotlin-native-prebuilt-*-$cpfVer" -and $_.FullName -ne $CpfDist } |
            Where-Object { Test-Path (Join-Path (Get-PlatformDir $_.FullName) 'ios_arm64') }
        if ($usable) {
            $SourceDist = ($usable | Sort-Object Name -Descending)[0].FullName
        } else {
            $tempDir = Join-Path ([System.IO.Path]::GetTempPath()) ("cpf-apple-libs-" + [Guid]::NewGuid().ToString('N'))
            New-Item -ItemType Directory -Force -Path $tempDir | Out-Null
            $tgz = Join-Path $tempDir "kotlin-native-prebuilt-$cpfVer-macos-aarch64.tar.gz"
            $url = "https://maven.eazytec-cloud.com/nexus/repository/maven-public/org/jetbrains/kotlin/kotlin-native-prebuilt/$cpfVer/kotlin-native-prebuilt-$cpfVer-macos-aarch64.tar.gz"
            Write-Host "正在从 CPF 仓库下载同版本 macOS 发行包以提取 ios_* 平台库: $url"
            & curl.exe -fL --retry 3 -o $tgz $url
            if ($LASTEXITCODE -ne 0) {
                throw "从 CPF 仓库下载失败（exit=$LASTEXITCODE）：$url"
            }
            $extractRoot = Join-Path $tempDir 'extract'
            New-Item -ItemType Directory -Force -Path $extractRoot | Out-Null
            & tar.exe -xzf $tgz -C $extractRoot
            if ($LASTEXITCODE -ne 0) {
                throw "解压 CPF macOS 发行包失败（exit=$LASTEXITCODE）。"
            }
            $rootDir = Get-ChildItem $extractRoot -Directory | Select-Object -First 1
            if (-not $rootDir -or -not (Test-Path (Join-Path (Get-PlatformDir $rootDir.FullName) 'ios_arm64'))) {
                throw "解压后的 CPF macOS 发行包内未找到 klib/platform/ios_arm64。"
            }
            $SourceDist = $rootDir.FullName
        }
    }

    $srcPlatform = Get-PlatformDir $SourceDist
    Write-Host "CPF  发行包: $CpfDist"
    Write-Host "平台库来源: $SourceDist"

    $copied = 0
    $kept = 0
    foreach ($t in $targets) {
        $src = Join-Path $srcPlatform $t
        $dst = Join-Path $dstPlatform $t
        if (-not (Test-Path $src)) {
            Write-Warning "来源里没有 $t，跳过。"
            continue
        }
        if (Test-Path $dst) {
            Write-Host "已存在，跳过: $t"
            $kept++
            continue
        }
        Copy-Item -Path $src -Destination $dst -Recurse
        Write-Host "已复制: $t"
        $copied++
    }

    Write-Host ""
    Write-Host "完成：复制 $copied 项，保留 $kept 项。"
    Write-Host "验证：JAVA_HOME=... ./gradlew :shared:compileKotlinIosArm64 :ui:compileKotlinIosArm64"
    Write-Host "注意：Windows 只能验证 iOS klib 编译；link / Xcode / 模拟器 / 真机仍需 macOS。"
} finally {
    if ($tempDir -and (Test-Path $tempDir)) {
        Remove-Item -Recurse -Force $tempDir -ErrorAction SilentlyContinue
    }
}
