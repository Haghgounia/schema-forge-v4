@echo off
setlocal EnableExtensions
cd /d "%~dp0.."
if not exist "mvnw.cmd" (
    echo [ERROR] This is not the SchemaForge project root.
    exit /b 2
)
set "EA_MAIN=src\main\java\com\behsazan\schemaforge\application\EaGenerationOrchestrator.java"
set "EA_TEST=src\test\java\com\behsazan\schemaforge\application\EaPerTableValidationScopeRegressionTest.java"
if not exist "%EA_MAIN%" (
    echo [ERROR] Missing EaGenerationOrchestrator.java. Restore the project before running this gate.
    exit /b 3
)
if not exist "%EA_TEST%" (
    echo [ERROR] Missing EaPerTableValidationScopeRegressionTest.java. Extract the R2 delta.
    exit /b 3
)
findstr /C:"static String recoveryWarningsForTable" "%EA_MAIN%" >nul
if errorlevel 1 (
    echo [ERROR] The main Java source does not contain recoveryWarningsForTable.
    echo [ACTION] The previous delta was not fully applied. Back up local edits and extract the R2 ZIP with overwrite enabled.
    echo [ACTION] Re-run this acceptance script after the source file has been replaced.
    exit /b 4
)
findstr /C:"SchemaForge EA import findings (model-wide)" "%EA_MAIN%" >nul
if errorlevel 1 (
    echo [ERROR] EA model-wide issue reporting is missing from the installed source.
    echo [ACTION] Back up local edits and reapply the R2 ZIP, then retry.
    exit /b 4
)
echo [STEP 1/1] Clean compile and run EA validation scope tests for 7 DBMS
call mvnw.cmd clean -Dtest=EaPerTableValidationScopeRegressionTest,DdlIssueRenderingTest,EnterpriseArchitectFkAssociationRecoveryTest test
if errorlevel 1 (
    echo [FAIL] EA validation scope regression did not pass; no acceptance claimed.
    exit /b 1
)
echo [PASS] Targeted EA validation scope regression.
echo [NEXT] Restart backend, regenerate the Customer EA ZIP with all seven DBMS.
echo [NEXT] py -3 scripts\verify-ea-validation-scope-20261114.py "C:\path\to\new-output.zip"
exit /b 0
