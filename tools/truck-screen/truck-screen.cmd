@echo off
rem Double-click to open the truck screen. Options are passed on, e.g. truck-screen.cmd -Pair
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0truck-screen.ps1" %*
pause
