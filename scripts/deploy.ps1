# For development: builds both APKs, installs them on a device, activates the face and pairs it.
#   .\scripts\deploy.ps1                 the emulator
#   .\scripts\deploy.ps1 -Device <id>    another device, by its id in "adb devices" (e.g. the real watch)
#   -DisplayApp <path>                   the WingMon app's folder, when it is not next to this one
param([string]$Device = "emulator-5554", [string]$DisplayApp)
$ErrorActionPreference = "Stop"
. "$PSScriptRoot\env.ps1"

Assert-Adb
Build-Apks
Install-Apks $Device
$app = Find-DisplayApp $DisplayApp
if ($app) {
    if (Send-Pairing $Device $app) { Write-Host "Restart WingMon: its watch link was just turned on." }
} else {
    Write-Host "WingMon app not found, so the face was installed but not paired. Pass -DisplayApp <path>."
}
