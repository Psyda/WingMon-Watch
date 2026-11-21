# Saves a screenshot of a watch to screenshots\<name>.png (default: watch.png).
#   .\scripts\screenshot.ps1 face                  the emulator
#   .\scripts\screenshot.ps1 face -Device <id>     another device, by its id in "adb devices"
param([string]$Name = "watch", [string]$Device = "emulator-5554")
. "$PSScriptRoot\env.ps1"

$dir = Join-Path $Root "screenshots"
New-Item -ItemType Directory -Force $dir | Out-Null
& $Adb -s $Device shell screencap -p /sdcard/screen.png
& $Adb -s $Device pull /sdcard/screen.png (Join-Path $dir "$Name.png") | Out-Null
Join-Path $dir "$Name.png"
