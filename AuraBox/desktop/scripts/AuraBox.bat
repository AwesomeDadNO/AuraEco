@echo off
rem AuraBox for Windows. Java and libVLC are included.
cd /d "%~dp0"
if exist "runtime\bin\javaw.exe" (start "" "runtime\bin\javaw.exe" -jar AuraBox-windows-x64.jar %*) else (start "" javaw -jar AuraBox-windows-x64.jar %*)
