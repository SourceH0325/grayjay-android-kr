@echo off
chcp 65001 >nul
setlocal enabledelayedexpansion
cd /d "%~dp0"

echo ==================================================
echo   Grayjay Android (KR) APK Build Script
echo ==================================================
echo.

where java >nul 2>&1
if errorlevel 1 goto :no_java

if exist "local.properties" goto :sdk_ok
if defined ANDROID_HOME (
    set "SDK_ESC=%ANDROID_HOME:\=\\%"
    echo sdk.dir=!SDK_ESC!> local.properties
    echo [INFO] Created local.properties from ANDROID_HOME.
    goto :sdk_ok
)
if defined ANDROID_SDK_ROOT (
    set "SDK_ESC=%ANDROID_SDK_ROOT:\=\\%"
    echo sdk.dir=!SDK_ESC!> local.properties
    echo [INFO] Created local.properties from ANDROID_SDK_ROOT.
    goto :sdk_ok
)
if exist "%LOCALAPPDATA%\Android\Sdk" (
    set "DEFAULT_SDK=%LOCALAPPDATA%\Android\Sdk"
    set "SDK_ESC=!DEFAULT_SDK:\=\\!"
    echo sdk.dir=!SDK_ESC!> local.properties
    echo [INFO] Created local.properties from default Android SDK path.
    goto :sdk_ok
)
echo [WARN] local.properties / ANDROID_HOME not found.
echo        Android Studio SDK path may be required.
echo.

:sdk_ok
if exist ".git" goto :git_ok
where git >nul 2>&1
if errorlevel 1 goto :no_git
echo [INFO] Initializing local Git repo for grgit version plugin...
git init >nul 2>&1
git config user.name "Local Build" >nul 2>&1
git config user.email "local@build.invalid" >nul 2>&1
git add .gitignore >nul 2>&1
git commit -m "Initial local commit" --allow-empty >nul 2>&1

:git_ok
if exist "dep\futopay\android" goto :futopay_ok
where git >nul 2>&1
if errorlevel 1 goto :no_git_futopay
echo [INFO] Cloning dep\futopay (futopayclientlibraries)...
if exist "dep\futopay" rmdir /s /q "dep\futopay"
git clone --depth 1 https://gitlab.futo.org/videostreaming/futopayclientlibraries.git dep\futopay
if errorlevel 1 goto :futopay_fail

:futopay_ok
set "TASK=%~1"
if not "%TASK%"=="" goto :run_build

echo Select build variant:
echo   1. Stable Debug   (Recommended - ready to install)
echo   2. Stable Release
echo   3. Unstable Debug
echo   4. Playstore Debug
echo.
set "CHOICE="
set /p "CHOICE=Enter number [default: 1]: "
if "%CHOICE%"=="" set "CHOICE=1"

if "%CHOICE%"=="1" set "TASK=assembleStableDebug"
if "%CHOICE%"=="2" set "TASK=assembleStableRelease"
if "%CHOICE%"=="3" set "TASK=assembleUnstableDebug"
if "%CHOICE%"=="4" set "TASK=assemblePlaystoreDebug"

if "%TASK%"=="" goto :bad_choice

:run_build
echo.
echo [BUILD] Running: gradlew.bat :app:%TASK%
echo.
call gradlew.bat :app:%TASK%
if errorlevel 1 goto :build_fail

echo.
echo ==================================================
echo   BUILD SUCCEEDED! Output APK files:
echo ==================================================
for /r "app\build\outputs\apk" %%F in (*.apk) do (
    echo   %%F
)
echo.
set "OPEN_DIR="
set /p "OPEN_DIR=Open APK output folder? (Y/N) [Y]: "
if "%OPEN_DIR%"=="" set "OPEN_DIR=Y"
if /i "%OPEN_DIR%"=="Y" (
    if exist "app\build\outputs\apk" explorer "app\build\outputs\apk"
)
goto :done

:no_java
echo [ERROR] Java not found in PATH. Please install JDK 17+ and set JAVA_HOME.
goto :fail

:no_git
echo [ERROR] .git folder is missing and Git is not installed.
echo         Please install Git so Gradle grgit plugin can run.
goto :fail

:no_git_futopay
echo [ERROR] dep\futopay\android is missing and Git is not installed.
echo         Please clone https://gitlab.futo.org/videostreaming/futopayclientlibraries into dep\futopay
goto :fail

:futopay_fail
echo [ERROR] Failed to clone dep\futopay. Check your internet connection.
goto :fail

:bad_choice
echo [ERROR] Invalid selection: %CHOICE%
goto :fail

:build_fail
echo.
echo [ERROR] Gradle build failed. Check the error log above.
goto :fail

:fail
echo.
pause
endlocal
exit /b 1

:done
echo.
pause
endlocal
exit /b 0