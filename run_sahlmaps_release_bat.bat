@echo off
chcp 65001 >nul
title SahlMaps - Local Release

cd /d "D:\Sahl_Apps\SahlMaps"
if errorlevel 1 (
    echo [ERROR] Folder not found: D:\Sahl_Apps\SahlMaps
    pause
    exit /b 1
)

if not exist ".\release_local.ps1" (
    echo [ERROR] release_local.ps1 not found in D:\Sahl_Apps\SahlMaps
    pause
    exit /b 1
)

powershell -NoProfile -ExecutionPolicy Bypass -File ".\release_local.ps1"

echo.
pause
