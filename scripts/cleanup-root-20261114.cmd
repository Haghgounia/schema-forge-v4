@echo off
setlocal EnableExtensions DisableDelayedExpansion
rem SchemaForge V4 - safe root cleanup based on source snapshot 2026-11-14-0848.
rem Default: preview only. Opt-in: --apply. Never deletes files.

if not "%~1"=="" if /I not "%~1"=="--apply" (
  echo [ERROR] Unsupported option. Use no arguments for preview or --apply to move.
  exit /b 2
)
set "APPLY=0"
if /I "%~1"=="--apply" set "APPLY=1"

pushd "%~dp0.." >nul 2>&1
if errorlevel 1 (
  echo [ERROR] Cannot find project root adjacent to scripts directory.
  exit /b 2
)
if not exist "pom.xml" (
  echo [ERROR] pom.xml not found; refusing to operate outside SchemaForge root.
  popd
  exit /b 2
)

set "DEST_RECEIPTS=docs\archive\patch-receipts"
set "DEST_RELEASES=docs\releases"
set "COLLISION=0"
set "ERRORS=0"

rem Preflight ALL destinations before making any change.
call :check "COL-R1-MANIFEST.json" "%DEST_RECEIPTS%"
call :check "CUSTOMER-XMI-PATCH-MANIFEST.json" "%DEST_RECEIPTS%"
call :check "README-COLLATERAL-DDL-PORTABILITY-R1.txt" "%DEST_RECEIPTS%"
call :check "README-CUSTOMER-XMI-PREFLIGHT-R1.txt" "%DEST_RECEIPTS%"
call :check "V060-Oracle-JSON-Hotfix-Release-Notes.md" "%DEST_RELEASES%"
if "%COLLISION%"=="1" (
  echo [ERROR] Destination collision detected. No files moved.
  popd
  exit /b 3
)

if "%APPLY%"=="0" (
  echo [DRY-RUN] No files will be changed. Use --apply when ready.
) else (
  echo [APPLY] Moving only the five approved root files. No deletion.
)
call :handle "COL-R1-MANIFEST.json" "%DEST_RECEIPTS%"
call :handle "CUSTOMER-XMI-PATCH-MANIFEST.json" "%DEST_RECEIPTS%"
call :handle "README-COLLATERAL-DDL-PORTABILITY-R1.txt" "%DEST_RECEIPTS%"
call :handle "README-CUSTOMER-XMI-PREFLIGHT-R1.txt" "%DEST_RECEIPTS%"
call :handle "V060-Oracle-JSON-Hotfix-Release-Notes.md" "%DEST_RELEASES%"

if "%APPLY%"=="1" (
  echo.
  echo [INFO] Review changes before committing:
  where git >nul 2>&1
  if not errorlevel 1 git status --short
)
if "%ERRORS%"=="1" (
  echo [ERROR] Some moves failed. Files that were moved remain in the archive directories.
  popd
  exit /b 4
)
echo [OK] Root cleanup completed in requested mode.
popd
exit /b 0

:check
if exist "%~1" if exist "%~2\%~1" (
  echo [COLLISION] %~1 - destination already exists: %~2\%~1
  set "COLLISION=1"
)
exit /b 0

:handle
if not exist "%~1" (
  if exist "%~2\%~1" (
    echo [ALREADY ARCHIVED] %~1
  ) else (
    echo [ABSENT] %~1
  )
  exit /b 0
)
if "%APPLY%"=="0" (
  echo [MOVE PLAN] %~1  --^>  %~2\%~1
  exit /b 0
)
if not exist "%~2" (
  mkdir "%~2" >nul 2>&1
  if errorlevel 1 (
    echo [ERROR] Cannot create directory: %~2
    set "ERRORS=1"
    exit /b 1
  )
)
move "%~1" "%~2\%~1" >nul
if errorlevel 1 (
  echo [ERROR] Could not move: %~1
  set "ERRORS=1"
  exit /b 1
)
echo [MOVED] %~1  --^>  %~2\%~1
exit /b 0
