@echo off
setlocal EnableExtensions
cd /d "%~dp0.."
if not exist "mvnw.cmd" (
    echo [ERROR] Run from a SchemaForge project with mvnw.cmd.
    exit /b 2
)
set "EA_PARSER=src\main\java\com\behsazan\schemaforge\specification\parser\ea\EnterpriseArchitectXmlParser.java"
set "EA_TEST=src\test\java\com\behsazan\schemaforge\specification\parser\ea\EaFkNameCollisionDeterministicRecoveryTest.java"
if not exist "%EA_PARSER%" (
    echo [ERROR] Missing EA parser source.
    exit /b 3
)
if not exist "%EA_TEST%" (
    echo [ERROR] Missing collision regression test. Extract the entire delta ZIP.
    exit /b 3
)
findstr /C:"EA_FK_SOURCE_NAME_COLLISION_RECOVERED" "%EA_PARSER%" >nul
if errorlevel 1 (
    echo [ERROR] The EA collision parser fix is not installed.
    echo [ACTION] Back up local edits and extract the delta ZIP with overwrite enabled.
    exit /b 4
)
set "TESTS=EaFkNameCollisionDeterministicRecoveryTest,EnterpriseArchitectFkAssociationRecoveryTest,EaPerTableValidationScopeRegressionTest,DdlIssueRenderingTest"
if "%~1"=="" (
    echo [STEP] Clean compile and run regression suite. The external Customer XMI test will be skipped.
    call mvnw.cmd clean "-Dtest=%TESTS%" test
) else (
    if not exist "%~1" (
        echo [ERROR] Input Customer EA XMI not found: %~1
        exit /b 5
    )
    echo [STEP] Clean compile and run regression suite on the supplied Customer XMI.
    if "%~2"=="" (
        echo [INFO] No exact FK count provided. Validating the 540-FK minimum and reference graph.
    ) else (
        echo [ASSERT] Expected canonical FK count: %~2
    )
    if not "%~3"=="" echo [ASSERT] Expected recovered-name warning count: %~3
    call mvnw.cmd clean "-Dtest=%TESTS%" "-Dschemaforge.ea.customer.xmi=%~1" "-Dschemaforge.ea.expectedFkCount=%~2" "-Dschemaforge.ea.expectedRecoveredCount=%~3" test
)
if errorlevel 1 (
    echo [FAIL] FK collision recovery has not passed acceptance.
    exit /b 1
)
echo [PASS] Targeted Java regression suite.
echo [NEXT] Restart the backend and regenerate the same Customer XMI used in this test.
echo [NEXT] py -3 scripts\verify-ea-fk-collision-20261114.py "C:\path\to\new-output.zip" --expected-fks ACTUAL_FK_COUNT
exit /b 0
