# SchemaForge V4 — Input Safety P0-R2 Regression Alignment (2026-11-28)

## Baseline

Apply this **cumulative, complete replacement-file ZIP** to SchemaForge 4.0.1 based on `schema-forge-v4-2026-11-28-1209.zip`. It contains the P0/R1 implementation and the R2 test correction. It is not a `.patch` and does not contain a complete project checkout.

## Evidence from the targeted clean Maven run

- `mvnw.cmd clean -Dtest=SchemaParityBlockingRegressionTest,UnifiedMigrationControlsRegressionTest,EaGenerationOrchestratorTest,EaPlatformSelectionAcceptanceTest,SchemaForgeEaPerTableOutputTest test`
- Total: **30 tests, 29 passed, 1 failed, 0 errors**.
- Only failing assertion: `SchemaForgeEaPerTableOutputTest.shouldPlaceEaComparisonWorkbooksInPerDialectPerTableFolders`, around line 261 in R1.
- The 67-entry comparison ZIP from the prior full run contains Oracle `reports/schema-parity/oracle/{table}.review.sql` plus Oracle precheck/postcheck/review controls but no executable `migration/oracle/*.sql`. Executable Flyway migration entries exist for PostgreSQL, DB2 z/OS, DB2 LUW, SQL Server, and MySQL. MariaDB metadata is intentionally unavailable in the fixture.

## R2 correction

- **Only one Java test file changes relative to R1:** `src/test/java/com/behsazan/schemaforge/SchemaForgeEaPerTableOutputTest.java`.
- Keep `assertArtifactCount(67, entries)` and the Oracle review/precheck/postcheck path checks unchanged.
- Explicitly assert that **no executable Oracle Flyway migration** is emitted in this review-only scenario.
- Require both executable Flyway migration files only for the **five eligible DBMS** listed above. Keep MariaDB skipped assertions.
- Add meaningful failure messages to the per-platform migration checks.

This corrects an inconsistent test expectation; it does **not** weaken the production fail-closed policy, does not modify the Oracle migration generator and does not suppress a failed or blocked migration.

## Validation

- PASS: Verified source edit and that all other R1 Java files are byte-for-byte unchanged.
- PASS: Checked the ZIP paths and SHA-256 entries.
- PASS: Verified the assertions against the published 67-entry ZIP inventory.
- NOT RUN HERE: Maven/Surefire integration; full regression and actual live DBMS execution still require the project environment.

## Windows verification

```cmd
cd /d E:\Git\schema-forge
mvnw.cmd clean -Dtest=SchemaForgeEaPerTableOutputTest test
mvnw.cmd clean -Dtest=SchemaParityBlockingRegressionTest,UnifiedMigrationControlsRegressionTest,EaGenerationOrchestratorTest,EaPlatformSelectionAcceptanceTest,SchemaForgeEaPerTableOutputTest test
mvnw.cmd clean test
```
