@echo off
@rem Spatial Mochi Emulator Build and Run Wrapper
setlocal
title Spatial Mochi - Emulator Build and Run
set "NO_PAUSE=0"
for %%A in (%*) do (
    if /I "%%~A"=="-NoPause" set "NO_PAUSE=1"
    if /I "%%~A"=="/NoPause" set "NO_PAUSE=1"
)
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\emulator-build-and-run.ps1" %*
set "EXIT_CODE=%ERRORLEVEL%"
if "%NO_PAUSE%"=="0" (
    echo.
    echo Press any key to exit...
    pause >nul
)
exit /b %EXIT_CODE%
