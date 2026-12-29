param(
    [string]$Plugin = "",
    [int]$CoreVersionCode = 40,
    [string]$CoreVersionName = "4.0.0",
    [int]$MinCoreVersionCode = 40
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

$distDir = Join-Path $root "dist"
if (-not (Test-Path $distDir)) {
    New-Item -ItemType Directory -Path $distDir | Out-Null
}

$pluginDefs = @(
    @{ id = "notifications";     module = "plugin-notifications";     asset = "bes-plugin-notifications.apk";     pkg = "com.deangelis.betterecosystemservices.plugin.notifications";     name = "Notification sync" },
    @{ id = "calendar";          module = "plugin-calendar";          asset = "bes-plugin-calendar.apk";          pkg = "com.deangelis.betterecosystemservices.plugin.calendar";          name = "Smart Calendar Sync" },
    @{ id = "sharing";           module = "plugin-sharing";           asset = "bes-plugin-sharing.apk";           pkg = "com.deangelis.betterecosystemservices.plugin.sharing";           name = "Screen sharing" },
    @{ id = "second_screen";     module = "plugin-second-screen";     asset = "bes-plugin-second-screen.apk";     pkg = "com.deangelis.betterecosystemservices.plugin.secondscreen";      name = "Second screen" },
    @{ id = "files";             module = "plugin-storage";           asset = "bes-plugin-storage.apk";           pkg = "com.deangelis.betterecosystemservices.plugin.storage";           name = "Storage" },
    @{ id = "connected_devices"; module = "plugin-connected-devices"; asset = "bes-plugin-connected-devices.apk"; pkg = "com.deangelis.betterecosystemservices.plugin.connecteddevices";  name = "Connected devices" },
    @{ id = "intelligence";      module = "plugin-intelligence";      asset = "bes-plugin-intelligence.apk";      pkg = "com.deangelis.betterecosystemservices.plugin.intelligence";      name = "Intelligence sync" }
)

function Get-GradleVersion($moduleDir) {
    $gradle = Get-Content (Join-Path $root "$moduleDir\build.gradle.kts") -Raw
    $vc = [int]([regex]::Match($gradle, 'versionCode\s*=\s*(\d+)').Groups[1].Value)
    $vn = [regex]::Match($gradle, 'versionName\s*=\s*"([^"]+)"').Groups[1].Value
    return @{ versionCode = $vc; versionName = $vn }
}

function Get-Sha256($filePath) {
    return (Get-FileHash -Path $filePath -Algorithm SHA256).Hash.ToLowerInvariant()
}

$tasks = @()
if ([string]::IsNullOrWhiteSpace($Plugin)) {
    $tasks += ":app:assembleDebug"
    $tasks += ":wear:assembleDebug"
    foreach ($p in $pluginDefs) {
        $tasks += ":$($p.module):assembleDebug"
    }
} elseif ($Plugin -eq "core") {
    $tasks += ":app:assembleDebug"
} else {
    $match = $pluginDefs | Where-Object { $_.id -eq $Plugin -or $_.module -eq $Plugin }
    if (-not $match) { throw "Unknown plugin: $Plugin" }
    if ($match.module -eq "plugin-notifications") {
        $tasks += ":wear:assembleDebug"
    }
    $tasks += ":$($match.module):assembleDebug"
}

Write-Host "Building Gradle tasks: $($tasks -join ' ')"
& .\gradlew.bat @tasks --max-workers=2 --console=plain
if ($LASTEXITCODE -ne 0) { throw "Gradle build failed with exit code $LASTEXITCODE" }

# Copy built APKs into dist/
$coreSrc = Join-Path $root "app\build\outputs\apk\debug\app-debug.apk"
$coreDst = Join-Path $distDir "bes-core.apk"
if (Test-Path $coreSrc) {
    Copy-Item $coreSrc $coreDst -Force
}

$wearSrc = Join-Path $root "wear\build\outputs\apk\debug\BesWear-debug.apk"
$wearDst = Join-Path $distDir "bes-wear.apk"
if (Test-Path $wearSrc) {
    Copy-Item $wearSrc $wearDst -Force
}

foreach ($p in $pluginDefs) {
    $src = Join-Path $root "$($p.module)\build\outputs\apk\debug\$($p.module)-debug.apk"
    $dst = Join-Path $distDir $p.asset
    if (Test-Path $src) {
        Copy-Item $src $dst -Force
    }
}

# Build manifest.json from all present APKs in dist/
$coreVer = Get-GradleVersion "app"
$coreEntry = [ordered]@{
    asset       = "bes-core.apk"
    packageName = "com.deangelis.betterecosystemservices"
    versionCode = $coreVer.versionCode
    versionName = $coreVer.versionName
    sha256      = if (Test-Path $coreDst) { Get-Sha256 $coreDst } else { "" }
}

$pluginsObj = [ordered]@{}
foreach ($p in $pluginDefs) {
    $ver = Get-GradleVersion $p.module
    $dst = Join-Path $distDir $p.asset
    $pluginsObj[$p.id] = [ordered]@{
        asset              = $p.asset
        packageName        = $p.pkg
        displayName        = $p.name
        versionCode        = $ver.versionCode
        versionName        = $ver.versionName
        minVersionCode     = $ver.versionCode
        minCoreVersionCode = $MinCoreVersionCode
        sha256             = if (Test-Path $dst) { Get-Sha256 $dst } else { "" }
    }
}

$manifest = [ordered]@{
    versionCode = $coreVer.versionCode
    versionName = $coreVer.versionName
    apiVersion  = 2
    core        = $coreEntry
    plugins     = $pluginsObj
}

$manifestJson = ($manifest | ConvertTo-Json -Depth 6) + "`n"
$manifestPath = Join-Path $distDir "manifest.json"
[System.IO.File]::WriteAllText($manifestPath, $manifestJson, [System.Text.UTF8Encoding]::new($false))

Write-Host "Release artifacts ready in $distDir :"
Get-ChildItem $distDir | Format-Table Name, Length -AutoSize
