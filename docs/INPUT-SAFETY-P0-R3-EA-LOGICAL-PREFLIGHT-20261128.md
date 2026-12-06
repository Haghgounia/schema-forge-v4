# SchemaForge V4 — P0-R3 Logical UML / EA XMI Preflight Diagnostic Correction

## Observed discrepancy (PFM-EA-XMI-2.1.xml)

- UI inspection correctly reports 65 UML classes, 586 properties, 119 associations, zero physical EA tables.
- Backend previously labeled the file `NO_EA_PHYSICAL_TABLES` because the logical-model classifier required OracleType comment hints.
- Actual EA extension includes `logicalTable` class stereotypes and `PFM_LogicalType` attribute tags; the file is an unapproved logical model.
- The UI correctly blocked DDL, but its error message called all no-physical-table models Logical even when the backend classified them otherwise.

## P0-R3 implementation

- `EaXmiPreflight`: Count distinct UML class IDs referenced with EA `logicalTable` stereotypes. Support logical type tag fallback, retaining legacy OracleType comment logic; do not promote logical classes to physical tables.
- Add `logicalTableCount` as an additive field to the JSON preflight response. Retain `schemaforge-ea-xmi-preflight/v1` and all existing fields.
- Use `LOGICAL_UML_NONPHYSICAL` for PFM and similar explicitly marked logical models, retain `NO_EA_PHYSICAL_TABLES` for unclassified UML.
- For mixed physical/logical XMI, physical class processing is unchanged and report explicitly notes excluded logical classes.
- UI shows the logical-table count and uses an appropriate error per `modelKind` for both Inspect and Generate actions.
- Add regression tests for PFM-like logicalTable, generic UML, mixed physical/logical documents, and UI messaging.

## Safety and scope

This is **diagnostic classification only**. It does not attempt logical-to-physical conversion, infer physical datatypes, create keys or grant authorization to generate DDL. All seven DBMS remain fail-closed when `physicalTableCount == 0`. It does not close the broader P1 universal error containment backlog.

## Acceptance checks (Windows)

```cmd
cd /d E:\Git\schema-forge
mvnw.cmd clean -Dtest=EaXmiPreflightRegressionTest,InputSqlSafetyValidator7DbmsTest test
mvnw.cmd clean test
cd ui
npm ci
npm test
npm run build
```

To enable a direct test of the real PFM input, use the application inspection endpoint or a local classpath integration test. The test suite includes representative PFM-style XMI.

## Packaging

The ZIP includes all complete changed files from P0/R1/R2 plus new R3 full files. It contains no .patch file and is intended to be extracted over the project root with overwrites. UI dist is **not** included, so production UI must be rebuilt with `npm run build` before redeploying the frontend.
