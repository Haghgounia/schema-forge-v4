# Customer XMI 2.1 Preflight - Windows acceptance UI dependency gate

Source baseline: `schema-forge-v4-2026-11-14-0910.zip`, version `4.0.1`.

## Reason

The targeted Maven suite passed 9 of 9 tests. The next stage failed with
`'tsc' is not recognized as an internal or external command`.

`ui/package.json` lists `typescript` in `devDependencies`, and the committed
`ui/package-lock.json` pins `typescript` at `5.9.3`. The source ZIP correctly
excludes `ui/node_modules`, so a fresh checkout needs an explicit install.

The uploaded 09:10 source ZIP also contains an older acceptance script that still
runs `EnterpriseArchitectXmlParserTest`, which requires the missing historical
`docs/samples/ea/ea-sample.xml` fixture. The updated acceptance script includes
only the two preflight-specific Java test classes and passes the real XMI path
in the same Maven invocation. Missing legacy fixtures are reported as warnings.

## Remedy (Windows CMD)

Close any Vite dev server in the UI directory before replacing dependencies.

```cmd
cd /d E:\Git\schema-forge\ui
node --version
npm --version
npm ci --include=dev
dir node_modules\.bin\tsc.cmd
npm run typecheck
node --disable-warning=ExperimentalWarning --experimental-strip-types --test tests\ea-xmi-preflight.test.mjs

cd /d E:\Git\schema-forge
call scripts\accept-customer-xmi-preflight-20261114.cmd "D:\Sample-Docs\Enterprise Archicture\Bank_Mellat_Customer_Model_EA_XMI_2_1_v0_6.xmi"
```

`npm ci` requires network access or cached packages and installs only local
UI dependencies. It does not modify `package.json`, the Maven backend, or
physical DDL generation.

## Scope of patch

- `scripts/accept-customer-xmi-preflight-20261114.cmd`: synced with the updated
  preflight acceptance flow; checks Node/npm and the local TypeScript binary,
  with an actionable failure message; **does not automatically install** packages.
- This maintenance note.

No production Java, TypeScript, or SQL generator source is changed. Runtime
execution on the target Windows machine remains to be verified.
