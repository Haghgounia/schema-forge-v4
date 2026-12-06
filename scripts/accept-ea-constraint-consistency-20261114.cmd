@echo off
setlocal EnableExtensions DisableDelayedExpansion
cd /d "%~dp0.."
if not exist "mvnw.cmd" (
    echo [ERROR] Missing mvnw.cmd in project root.
    exit /b 2
)
if not exist "src\test\java\com\behsazan\schemaforge\specification\parser\ea\EaConstraintConsistencyRegressionTest.java" (
    echo [ERROR] Missing EA Constraint Consistency R1 regression test. Install the entire ZIP.
    exit /b 3
)
findstr /C:"EA_FK_TARGET_KEY_MAPPING_RECOVERED" "src\main\java\com\behsazan\schemaforge\specification\parser\ea\EnterpriseArchitectXmlParser.java" >nul
if errorlevel 1 (
    echo [ERROR] Parser fix not installed, or a conflicting patch replaced it.
    exit /b 4
)
set "TESTS=EaConstraintConsistencyRegressionTest,EaFkNameCollisionDeterministicRecoveryTest,EnterpriseArchitectFkAssociationRecoveryTest,EaPerTableValidationScopeRegressionTest,DdlIssueRenderingTest"
if "%~1"=="" (
    echo [STEP] Targeted Maven tests; real Customer cohort skipped without XMI path.
    call mvnw.cmd clean "-Dtest=%TESTS%" test
) else (
    if not exist "%~1" (
        echo [ERROR] Customer XMI not found: %~1
        exit /b 5
    )
    echo [STEP] Targeted Maven tests with the fixed Customer EA XMI.
    echo [ASSERT] Customer 356 tables, 573 FK, 255 unique keys, 4 deduplications, 5 mappings.
    call mvnw.cmd clean "-Dtest=%TESTS%" "-Dschemaforge.ea.customer.xmi=%~1" "-Dschemaforge.ea.expectedFkCount=573" "-Dschemaforge.ea.expectedRecoveredCount=0" test
)
if errorlevel 1 (
    echo [FAIL] EA Constraint Consistency R1 acceptance.
    exit /b 1
)
echo [PASS] Targeted Maven regression suite.
echo [NEXT] Restart backend and regenerate the fixed Customer XMI for all seven DBMS.
echo [NEXT] py -3 scripts\verify-ea-constraint-consistency-20261114.py "C:\path\to\new-output.zip" --strict-7dbms
exit /b 0
