@echo off
rem Show the signature hash for the Entra ID "Android" platform registration.
rem This value is NOT a secret. It identifies this PC's debug signing key.
cd /d "%~dp0"
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0tools\show_signature_hash.ps1"
pause
