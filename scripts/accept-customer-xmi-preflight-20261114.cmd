@echo off
setlocal EnableExtensions DisableDelayedExpansion
pushd "%~dp0.." || exit /b 1

if "%~1"=="" (
    echo ERROR - Missing required customer XMI or XML file path.
    echo Usage: call scripts\accept-customer-xmi-preflight-20261114.cmd "D:\path\customer.xmi"
    goto failed
)
set "CUSTOMER_XMI=%~1"
if not exist "%CUSTOMER_XMI%" (
    echo ERROR - Customer XMI/XML file not found: "%CUSTOMER_XMI%"
    goto failed
)
if not exist "mvnw.cmd" (
    echo ERROR - Maven wrapper not found in the repository root.
    goto failed
)

REM This is the logical-XMI preflight gate, not the historical EA parser fixture suite.
REM Pass the real customer corpus to the same Maven command to prevent skipped tests.
echo [1/3] Running logical-XMI preflight and UML 2.1 regression tests with real corpus...
call mvnw.cmd "-Dschemaforge.customer.logical.file=%CUSTOMER_XMI%" "-Dtest=EaXmiPreflightRegressionTest,EnterpriseArchitectUml21OwnedRuleRegressionTest" test
if errorlevel 1 goto failed

echo [2/3] Checking unrelated legacy repository test fixture...
if exist "docs\samples\ea\ea-sample.xml" (
    echo INFO - Historical EA sample exists. The legacy parser suite can be run separately.
) else (
    echo WARNING - Missing docs\samples\ea\ea-sample.xml.
    echo WARNING - This is a source-packaging issue; it is not a customer preflight failure.
)

if not exist "ui\package.json" (
    echo ERROR - UI project not found at ui\package.json.
    goto failed
)
echo [3/3] Running console UI typecheck and EA/XMI preflight tests...
pushd "ui" || goto failed

where node >nul 2>&1
if errorlevel 1 (
    echo ERROR - Node.js was not found on PATH. Node.js 22.12.0 or newer is required.
    goto failed_ui
)
where npm >nul 2>&1
if errorlevel 1 (
    echo ERROR - npm was not found on PATH.
    goto failed_ui
)
node -e "const [major,minor]=process.versions.node.split('.').map(Number); process.exit(major>22 || major===22 && minor>=12 ? 0 : 1)"
if errorlevel 1 (
    echo ERROR - Node.js 22.12.0 or newer is required for this UI.
    node --version
    goto failed_ui
)
if not exist "node_modules\.bin\tsc.cmd" (
    echo ERROR - TypeScript CLI is not installed in ui\node_modules.
    echo ACTION - Run these commands once in the UI directory:
    echo          cd /d E:\Git\schema-forge\ui
    echo          npm ci --include=dev
    echo Then re-run this acceptance script from the repository root.
    echo NOTE - node_modules is intentionally excluded from Git and source ZIPs.
    goto failed_ui
)

call npm run typecheck
if errorlevel 1 goto failed_ui
call node --disable-warning=ExperimentalWarning --experimental-strip-types --test tests\ea-xmi-preflight.test.mjs
if errorlevel 1 goto failed_ui
popd

echo PASS - Customer logical-XMI preflight acceptance gate completed.
echo NOTE - This does not certify historical sample-based tests or physical DDL execution.
popd
exit /b 0

:failed_ui
popd
:failed
 echo FAIL - See the first failed command above.
popd
exit /b 1
