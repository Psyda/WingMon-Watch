# For development: starts a Wear OS emulator and waits until it has booted.
#   .\scripts\start-emulator.ps1 [-Avd <name>]     default: Pixel_Watch_2 (see the README for creating it)
param([string]$Avd = "Pixel_Watch_2")
. "$PSScriptRoot\env.ps1"

Assert-Adb
if (-not (& $Adb devices | Select-String "emulator-\d+\s+(device|offline)")) {
    Start-Process $Emulator -ArgumentList "-avd", $Avd, "-no-boot-anim"
}
do {
    Start-Sleep -Seconds 2
    $booted = "$(& $Adb -s emulator-5554 shell getprop sys.boot_completed 2>$null)".Trim()
} until ($booted -eq "1")
"Emulator ready."
