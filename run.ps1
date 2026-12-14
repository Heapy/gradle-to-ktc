#Requires -Version 5.1
# Standalone launcher. This also supplies the body of install.ps1 via tools/embed.main.kts.
$Mode = 'Run'
$Version = $env:GRADLE_TO_KTC_VERSION
$DownloadRoot = $env:GRADLE_TO_KTC_DOWNLOAD_ROOT
$Sha256 = $env:GRADLE_TO_KTC_SHA256
$InstallDir = $env:GRADLE_TO_KTC_INSTALL_DIR
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
if ($env:PROCESSOR_ARCHITECTURE -ne 'AMD64' -and $env:PROCESSOR_ARCHITEW6432 -ne 'AMD64') {
    throw 'The Windows native release requires x64. Use the JVM JAR on JDK 17+ for other hosts.'
}
if (-not $Version) { $Version = '0.1.0' }
if (-not $DownloadRoot) { $DownloadRoot = 'https://github.com/Heapy/gradle-to-ktc/releases/download' }
if ($Version -cnotmatch '\Av?[0-9]+\.[0-9]+\.[0-9]+\z') { throw 'Invalid release version' }
if ($DownloadRoot -cnotmatch '^(https://|file:///)') { throw 'Use an HTTPS release URL or local file:/// mirror' }
if ($Sha256 -and $Sha256 -cnotmatch '\A[0-9a-f]{64}\z') { throw 'Invalid SHA-256' }
$tag = 'v' + ($Version -replace '^v', '')
$asset = 'gradle-to-ktc-windows-x64.tar.gz'
$url = $DownloadRoot.TrimEnd('/') + "/$tag/$asset"
$cacheRoot = if ($env:XDG_CACHE_HOME) { $env:XDG_CACHE_HOME } else { $env:LOCALAPPDATA }
$hash = [Security.Cryptography.SHA256]::Create()
try {
    $bytes = $hash.ComputeHash([Text.Encoding]::UTF8.GetBytes("$url`n$Sha256"))
    $origin = [BitConverter]::ToString($bytes).Replace('-', '').ToLowerInvariant()
} finally { $hash.Dispose() }
$cache = Join-Path $cacheRoot "gradle-to-ktc\$tag\windows-x64\$origin"
$binary = Join-Path $cache 'gradle-to-ktc.exe'
$binaryHash = Join-Path $cache 'binary.sha256'

function Get-ReleaseFile([string] $Uri, [string] $Destination) {
    if ($Uri.StartsWith('file:///')) {
        Copy-Item -LiteralPath ([uri]$Uri).LocalPath -Destination $Destination
    } else {
        Invoke-WebRequest -UseBasicParsing -Uri $Uri -OutFile $Destination
    }
}

if (!(Test-Path -LiteralPath $binary -PathType Leaf) -or
    !(Test-Path -LiteralPath $binaryHash -PathType Leaf) -or
    (Get-FileHash -Algorithm SHA256 -LiteralPath $binary).Hash -ne (Get-Content -Raw -LiteralPath $binaryHash).Trim()) {
    $temp = Join-Path $cache ([guid]::NewGuid().ToString())
    New-Item -ItemType Directory -Path $temp -Force | Out-Null
    try {
        $archive = Join-Path $temp $asset
        if (-not $Sha256) {
            Get-ReleaseFile "$url.sha256" "$archive.sha256"
            $line = (Get-Content -Raw -LiteralPath "$archive.sha256").Trim()
            if ($line -cnotmatch ('^([0-9a-f]{64})[ \t]+' + [regex]::Escape($asset) + '$')) {
                throw 'Invalid checksum file'
            }
            $Sha256 = $Matches[1]
        }
        Get-ReleaseFile $url $archive
        if ((Get-FileHash -Algorithm SHA256 -LiteralPath $archive).Hash -ne $Sha256) {
            throw "Checksum mismatch for $asset"
        }
        & "$env:SystemRoot\System32\tar.exe" -xzf $archive -C $temp gradle-to-ktc.exe
        if ($LASTEXITCODE -ne 0) { throw 'Extraction failed' }
        $cli = Join-Path $temp 'gradle-to-ktc.exe'
        if ((Get-Item -LiteralPath $cli).Length -eq 0) { throw 'Missing executable' }
        $digest = (Get-FileHash -Algorithm SHA256 -LiteralPath $cli).Hash
        Move-Item -Force -LiteralPath $cli -Destination $binary
        Set-Content -LiteralPath $binaryHash -Value $digest -Encoding Ascii
    } finally { Remove-Item -Recurse -Force -LiteralPath $temp }
}
if ($Mode -eq 'Install') {
    if (-not $InstallDir) { $InstallDir = Join-Path $HOME '.local\bin' }
    $target = Join-Path $InstallDir 'gradle-to-ktc.exe'
    New-Item -ItemType Directory -Path $InstallDir -Force | Out-Null
    if (Test-Path -LiteralPath $target -PathType Container) { throw 'The destination is a directory' }
    $staging = Join-Path $InstallDir ([guid]::NewGuid().ToString())
    try {
        Copy-Item -LiteralPath $binary -Destination $staging
        Move-Item -Force -LiteralPath $staging -Destination $target
    } finally {
        if (Test-Path -LiteralPath $staging) { Remove-Item -Force -LiteralPath $staging }
    }
    Write-Output "Installed $tag in $target"
    return
}
& $binary @args
exit $LASTEXITCODE
