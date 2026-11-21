# Puts the watch face on a watch and pairs it with the WingMon app on this PC.
# Run setup.cmd in the project folder (or this script) and follow the prompts.
#
#   -Device <id>        which watch, by its id in "adb devices" (asked if there are several)
#   -DisplayApp <path>  the WingMon app's folder (found by itself when it sits next to this folder)
#   -Build              build the APKs from source instead of using the ones in dist\
param([string]$Device, [string]$DisplayApp, [switch]$Build)
$ErrorActionPreference = "Stop"
. "$PSScriptRoot\env.ps1"

function Step([string]$text) { Write-Host "`n== $text" -ForegroundColor Cyan }

Step "Checking tools"
Assert-Adb
Write-Host "adb: $Adb"

Step "Finding the watch"
if (-not $Device) {
    $found = @(Get-Devices)
    if (-not $found) {
        Write-Host @"
No watch is connected. On the watch:
  1. Settings > System > About > tap "Build number" seven times (turns on Developer options).
  2. Settings > Developer options > turn on "ADB debugging" and "Wireless debugging".
     The watch must be on the same Wi-Fi as this PC.
  3. In Wireless debugging, tap "Pair new device". It shows an address and a code.
"@
        $pairAt = Read-Host "Type the pairing address (ip:port), or press Enter if this watch was paired before"
        if ($pairAt) { & $Adb pair $pairAt } # adb asks for the code itself
        foreach ($try in 1..10) {
            $found = @(Get-Devices)
            if ($found) { break }
            Start-Sleep -Seconds 2
        }
        if (-not $found) {
            $connectAt = Read-Host "Still not visible. Type the 'IP address & port' from the main Wireless debugging screen"
            if ($connectAt) { & $Adb connect $connectAt | Out-Null; $found = @(Get-Devices) }
        }
    }
    if (-not $found) { throw "No watch found." }
    if ($found.Count -gt 1) {
        for ($i = 0; $i -lt $found.Count; $i++) { Write-Host "  [$($i + 1)] $($found[$i])" }
        $Device = $found[[int](Read-Host "Which one (number)") - 1]
    } else {
        $Device = $found[0]
    }
}
$sdk = [int](& $Adb -s $Device shell getprop ro.build.version.sdk)
Write-Host "Watch: $Device (Android API $sdk)"
if ($sdk -lt 34) { throw "This watch runs an older Wear OS. The face needs Wear OS 5 or newer." }

Step "Getting the watch apps"
$have = (Test-Path "$Root\dist\WingMon-data.apk") -and (Test-Path "$Root\dist\WingMon-face.apk")
if ($Build -or -not $have) {
    if (-not $Build) { Write-Host "No APKs in dist\, so building them from source." }
    Build-Apks
}
Write-Host "Using the APKs in $Root\dist"

Step "Installing"
Install-Apks $Device

Step "Pairing with WingMon"
$app = Find-DisplayApp $DisplayApp
if (-not $app) {
    $app = Find-DisplayApp (Read-Host "Where is the WingMon app's folder")
    if (-not $app) { throw "That folder does not look like the WingMon app (no watch.js in it)." }
}
Write-Host "WingMon: $app"
$restart = Send-Pairing $Device $app

Write-Host "`nDone. The face is on the watch and paired with this PC." -ForegroundColor Green
if ($restart) {
    Write-Host "Start WingMon now (or quit and start it again if it is running): its watch link was just turned on." -ForegroundColor Yellow
}
