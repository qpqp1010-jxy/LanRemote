@echo off
rem ---------------------------------------------------------------------------
rem Bootstrap launcher for this repo (there is no official gradle-wrapper.jar).
rem First run downloads Gradle 7.6.4 into %GRADLE_USER_HOME%\wrapper\lanremote,
rem later runs reuse it. To switch to the official wrapper, install Gradle 7.6.4
rem and run:  gradle wrapper --gradle-version 7.6.4
rem Mirror:   set GRADLE_DIST_URL=https://mirrors.cloud.tencent.com/gradle/gradle-7.6.4-bin.zip
rem ---------------------------------------------------------------------------
setlocal

set "GRADLE_VERSION=7.6.4"
set "DIST_ZIP=gradle-%GRADLE_VERSION%-bin.zip"
if "%GRADLE_DIST_URL%"=="" set "GRADLE_DIST_URL=https://services.gradle.org/distributions/%DIST_ZIP%"

if "%GRADLE_USER_HOME%"=="" (
    set "CACHE_DIR=%USERPROFILE%\.gradle\wrapper\lanremote"
) else (
    set "CACHE_DIR=%GRADLE_USER_HOME%\wrapper\lanremote"
)
set "GRADLE_HOME=%CACHE_DIR%\gradle-%GRADLE_VERSION%"

if exist "%GRADLE_HOME%\bin\gradle.bat" goto run

if not exist "%CACHE_DIR%" mkdir "%CACHE_DIR%"

if not exist "%CACHE_DIR%\%DIST_ZIP%" (
    echo gradlew: downloading Gradle %GRADLE_VERSION% ...
    powershell -NoProfile -ExecutionPolicy Bypass -Command "try { Invoke-WebRequest -UseBasicParsing -Uri '%GRADLE_DIST_URL%' -OutFile '%CACHE_DIR%\%DIST_ZIP%' } catch { Write-Error $_; exit 1 }"
    if errorlevel 1 exit /b 1
)

echo gradlew: extracting Gradle %GRADLE_VERSION% ...
powershell -NoProfile -ExecutionPolicy Bypass -Command "try { Expand-Archive -Force -Path '%CACHE_DIR%\%DIST_ZIP%' -DestinationPath '%CACHE_DIR%' } catch { Write-Error $_; exit 1 }"
if errorlevel 1 (
    del /q "%CACHE_DIR%\%DIST_ZIP%" 2>nul
    exit /b 1
)

if not exist "%GRADLE_HOME%\bin\gradle.bat" (
    echo gradlew: extraction failed, expected "%GRADLE_HOME%\bin\gradle.bat"
    exit /b 1
)

:run
call "%GRADLE_HOME%\bin\gradle.bat" %*
