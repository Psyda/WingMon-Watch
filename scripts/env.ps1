# Shared by the other scripts: . "$PSScriptRoot\env.ps1"
# Finds the tools on this PC (nothing here is tied to one machine) and holds the
# steps the scripts have in common.

$global:Root = Split-Path $PSScriptRoot -Parent

# ---------- Android SDK and adb ----------

function Find-Sdk {
    $fromFile = $null
    $props = Join-Path $Root "local.properties"
    if (Test-Path $props) {
        $line = Get-Content $props | Where-Object { $_ -match '^sdk\.dir=' } | Select-Object -First 1
        if ($line) { $fromFile = ($line -replace '^sdk\.dir=', '') -replace '\\:', ':' -replace '\\\\', '\' }
    }
    foreach ($dir in @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, $fromFile, "$env:LOCALAPPDATA\Android\Sdk")) {
        if ($dir -and (Test-Path (Join-Path $dir "platform-tools"))) { return $dir }
    }
    return $null
}

$global:Sdk = Find-Sdk
if ($Sdk) {
    $env:ANDROID_HOME = $Sdk
    $env:ANDROID_SDK_ROOT = $Sdk
}

# Prefer the SDK's adb: mixing two adb versions makes them restart each other's server.
$global:Adb = if ($Sdk) { Join-Path $Sdk "platform-tools\adb.exe" } else { (Get-Command adb -ErrorAction SilentlyContinue).Source }
$global:Emulator = if ($Sdk) { Join-Path $Sdk "emulator\emulator.exe" } else { $null }

function Assert-Adb {
    if (-not $Adb -or -not (Test-Path $Adb)) {
        throw "adb was not found. Install Android SDK Platform-Tools (https://developer.android.com/tools/releases/platform-tools) and add it to PATH, or set ANDROID_HOME."
    }
}

# Ids of the devices adb can use right now.
function Get-Devices {
    & $Adb devices | Select-String "^(\S+)\s+device$" | ForEach-Object { $_.Matches[0].Groups[1].Value }
}

# ---------- JDK (only needed to build) ----------

# The Android build needs JDK 17 or newer; JAVA_HOME often points at an older one.
function Find-Jdk {
    $homes = @($env:JAVA_HOME)
    foreach ($parent in @("$env:ProgramFiles\Java", "$env:ProgramFiles\Eclipse Adoptium", "$env:ProgramFiles\Microsoft", "$env:ProgramFiles\Zulu", "$env:USERPROFILE\.jdks", "$env:ProgramFiles\Android\Android Studio")) {
        if (Test-Path $parent) { $homes += (Get-ChildItem $parent -Directory | Sort-Object Name -Descending | ForEach-Object { $_.FullName }) }
    }
    foreach ($dir in $homes) {
        if (-not $dir) { continue }
        $release = Join-Path $dir "release"
        if (-not (Test-Path $release) -or -not (Test-Path (Join-Path $dir "bin\javac.exe"))) { continue }
        if ((Get-Content $release -Raw) -match 'JAVA_VERSION="(\d+)' -and [int]$Matches[1] -ge 17) { return $dir.TrimEnd('\') }
    }
    return $null
}

function Build-Apks {
    if (-not $Sdk) { throw "The Android SDK was not found. Set ANDROID_HOME, or put sdk.dir=<path> in local.properties." }
    $jdk = Find-Jdk
    if (-not $jdk) { throw "Building needs JDK 17 or newer. Install one (https://adoptium.net) or set JAVA_HOME to it." }
    $env:JAVA_HOME = $jdk
    Push-Location $Root
    try {
        & .\gradlew.bat assembleDebug --console=plain -q
        if ($LASTEXITCODE -ne 0) { throw "Build failed" }
    } finally { Pop-Location }
    New-Item -ItemType Directory -Force "$Root\dist" | Out-Null
    Copy-Item "$Root\datasource\build\outputs\apk\debug\datasource-debug.apk" "$Root\dist\WingMon-data.apk" -Force
    Copy-Item "$Root\watchface\build\outputs\apk\debug\watchface-debug.apk" "$Root\dist\WingMon-face.apk" -Force
}

# ---------- install and pair ----------

function Install-Apks([string]$Device) {
    foreach ($apk in "WingMon-data.apk", "WingMon-face.apk") {
        & $Adb -s $Device install -r "$Root\dist\$apk"
        if ($LASTEXITCODE -ne 0) { throw "Could not install $apk on $Device" }
    }
    # Make the face the active one.
    & $Adb -s $Device shell am broadcast -a com.google.android.wearable.app.DEBUG_SURFACE `
        --es operation set-watchface --es watchFaceId dev.wingmon.face | Out-Null
}

# The WingMon app's folder: the one given, else WINGMON_DIR, else a folder next to this one.
function Find-DisplayApp([string]$Given) {
    $isApp = { param($dir) $dir -and (Test-Path (Join-Path $dir "watch.js")) -and (Test-Path (Join-Path $dir "package.json")) }
    foreach ($dir in @($Given, $env:WINGMON_DIR)) { if (& $isApp $dir) { return (Resolve-Path $dir).Path } }
    $next = Get-ChildItem (Split-Path $Root -Parent) -Directory | Where-Object { & $isApp $_.FullName } | Select-Object -First 1
    if ($next) { return $next.FullName }
    return $null
}

# Tells the watch where this PC is and gives it the token the two share.
# Turns the display app's watch link on if it was off. Returns $true when the
# display app has to be (re)started for that to take effect.
function Send-Pairing([string]$Device, [string]$DisplayApp) {
    $dataDir = Join-Path $DisplayApp "data"
    $file = Join-Path $dataDir "watch.json"
    $cfg = @{}
    if (Test-Path $file) { (Get-Content $file -Raw | ConvertFrom-Json).PSObject.Properties | ForEach-Object { $cfg[$_.Name] = $_.Value } }
    $changed = $false
    if (-not $cfg.token) {
        $bytes = New-Object byte[] 24
        [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
        $cfg.token = [Convert]::ToBase64String($bytes).TrimEnd('=').Replace('+', '-').Replace('/', '_')
        $changed = $true
    }
    if (-not $cfg.enabled) { $cfg.enabled = $true; $changed = $true }
    if (-not $cfg.port) { $cfg.port = 8765 }
    if ($changed) {
        New-Item -ItemType Directory -Force $dataDir | Out-Null
        [IO.File]::WriteAllText($file, ($cfg | ConvertTo-Json)) # no BOM: the app reads this as plain JSON
    }

    # The emulator sees this PC as 10.0.2.2; a real watch needs its address on the home network.
    $address = "10.0.2.2"
    if ($Device -notmatch '^emulator-') {
        $route = Get-NetRoute -DestinationPrefix "0.0.0.0/0" | Sort-Object RouteMetric | Select-Object -First 1
        $address = (Get-NetIPAddress -InterfaceIndex $route.InterfaceIndex -AddressFamily IPv4 | Select-Object -First 1).IPAddress
    }
    $reply = & $Adb -s $Device shell am broadcast -n dev.wingmon.data/.PairReceiver -a dev.wingmon.data.PAIR `
        --es servers "http://${address}:$($cfg.port)" --es token $cfg.token
    if (-not ($reply -match 'data="paired"')) { throw "The watch did not accept the pairing: $($reply | Select-Object -Last 1)" }

    $listening = [bool](Get-NetTCPConnection -LocalPort $cfg.port -State Listen -ErrorAction SilentlyContinue)
    return ($changed -or -not $listening)
}
