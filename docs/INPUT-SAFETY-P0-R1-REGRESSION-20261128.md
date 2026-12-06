# SchemaForge V4 - Input Safety P0 R1 Regression Repair (2026-11-28)

## Source baseline

Apply to SchemaForge v4 4.0.1, baseline `schema-forge-v4-2026-11-28-1209.zip`. Includes all P0 candidate files and R1 corrections as **complete replacement files**. This is NOT a unified `.patch`.

## Evidence: full Maven run supplied by user

- 1152 tests, 8 failures, 0 errors, 14 skipped; Maven BUILD FAILURE.
- Three previously existing ZIP inventory count test failures: 11/13, 29/37, 53/67.
- Five further failures concerning UTF-8 Persian assertion, blocked outcome count, and premature migration/parity blocking.

## R1 production correction

`MigrationArtifactProducer` now distinguishes canonical input validation errors from dialect/DDL-render scoped errors (`EXPRESSION_DIALECT_UNSUPPORTED`, `DDL_PREFLIGHT_BLOCKED`, `DDL_RENDER_REJECTED`). When live metadata is available it computes a migration diff BEFORE applying dialect-specific executable SQL blockers. The resulting parity report preserves known DRIFT_DETECTED and Oracle Migration Control review artifacts. A blocked/unsafe migration remains non-executable. When metadata is unavailable the migration remains blocked if dialect-specific preflight already rejects it; otherwise it is skipped.

## Updated contract tests

- Oracle-only artifact inventory: 13 entries, including parity/dialect validation reports and summary; ensures no other DBMS report paths.
- Seven-DBMS EA ZIP inventory: 37 entries, including one parity report per DBMS.
- Metadata-enabled EA ZIP inventory: 67 entries, including per-DBMS reports and Oracle-only precheck/postcheck/review controls.
- Expected Persian EA alias text corrected from incorrectly decoded mojibake to UTF-8 `قانون نظارتی` (source `docs/samples/ea/ea-sample.xml`).
- SQL Server FK incompatible model: expected 3 blocked artifacts (per-table DDL, run-all, migration), and no executable migration.

## Local limited checks

- PASS: `javac` of revised `MigrationArtifactProducer` using a local stub for SLF4J (not a complete Maven build).
- PASS: standalone compiled Oracle temporal unique drift assessment: `DRIFT_DETECTED`, blocked migration, 1 Oracle migration controls entry.
- PASS: standalone PostgreSQL generated-expression drift assessment: `DRIFT_DETECTED`, blocked migration, 0 Oracle-only controls entries.
- PASS: ZIP integrity and exact-byte content comparison against checked-out source.
- NOT RUN: complete Maven full regression, REST/EA integration tests and live execution on seven DBMS. This R1 file set is still a **candidate**.

## Further risks and backlog

- `DirectoryDualDatabaseGenerationRunnerTest` reports one caught source datatype exception for `BIM.PROVINCES.POPULATION` while outer test passes; format-specific error containment and DBA-facing finding remain P1 work.
- Source-derived metadata exceptions must never log credentials. The REST exception negative test intentionally exercises `password=secret` and shows it in captured logs; production redaction needs verification.
- Changes in the quantity of report artifacts must remain guarded by per-kind/per-DBMS inventory tests, not just total ZIP counts.

## Windows tests

```
cd /d E:\Git\schema-forge
mvnw.cmd -Dtest=SchemaParityBlockingRegressionTest,UnifiedMigrationControlsRegressionTest,EaGenerationOrchestratorTest,EaPlatformSelectionAcceptanceTest,SchemaForgeEaPerTableOutputTest test
mvnw.cmd clean test
```
