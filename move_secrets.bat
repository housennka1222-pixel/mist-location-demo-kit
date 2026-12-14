@echo off
rem Move mist.* / ms.* / demo.* lines from local.properties
rem to %USERPROFILE%\.mist-demo\secrets.properties (outside the project folder).
cd /d "%~dp0"
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0tools\move_secrets.ps1"
pause
