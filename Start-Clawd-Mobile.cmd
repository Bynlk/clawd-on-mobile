@echo off
setlocal
title Clawd Mobile
if /I "%~1"=="--check" (
    powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0companion\desktop.ps1"
    if errorlevel 1 exit /b 1
    exit /b 0
)
if not "%~1"=="" exit /b 2
echo Starting Clawd with local agent monitoring and hook synchronization.
echo Leave this window open. Quit Clawd from the tray.
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0companion\desktop.ps1" -Open
if errorlevel 1 (
    echo Clawd Mobile could not start. See companion\README.md.
    pause
    exit /b 1
)
exit /b 0
