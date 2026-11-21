@echo off
rem Double-click to put the watch face on your watch and pair it with WingMon.
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\setup.ps1" %*
echo.
pause
