@echo off
setlocal
if not defined JAVA_HOME if exist "C:\Program Files\Java\jdk-17" set "JAVA_HOME=C:\Program Files\Java\jdk-17"
if not exist "%~dp0.tooling\gradle-8.13\bin\gradle.bat" (
  echo Please run: pwsh -File scripts/prepare.ps1
  exit /b 1
)
call "%~dp0.tooling\gradle-8.13\bin\gradle.bat" -p "%~dp0." %*
exit /b %ERRORLEVEL%
