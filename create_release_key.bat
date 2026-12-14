@echo off
rem Create the release signing key for app distribution (run once).
cd /d "%~dp0"
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0tools\create_release_key.ps1"
pause
