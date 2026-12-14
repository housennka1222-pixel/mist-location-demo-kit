@echo off
rem Build the demo app and install it on the phone connected by USB.
rem The secrets are read by Gradle on this PC only.
cd /d "%~dp0"
if not defined JAVA_HOME if exist "C:\Program Files\Android\Android Studio\jbr\bin\java.exe" set "JAVA_HOME=C:\Program Files\Android\Android Studio\jbr"
echo === Building and installing (first run can take a few minutes) ===
call gradlew.bat installDebug
if errorlevel 1 (
  echo.
  echo *** BUILD FAILED. Copy the red error lines above and send them to Claude. ***
  pause
  exit /b 1
)
set "ADB=%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe"
if exist "%ADB%" "%ADB%" shell am start -n jp.demo.mistlocation/.MainActivity >nul
echo.
echo === DONE. The app has been installed and started on the phone. ===
pause
