# SchemaForge V4 - EA per-table validation-scope fix (2026-11-14)

## Baseline and defect

Source baseline: `schema-forge-v4-2026-11-14-0949.zip` (`4.0.1`).
Input evidence: `Bank_Mellat_Customer_EA_XMI_1_1_Matched_v0_6.xml` and generated archive `schemaforge-ea-20261114-101110-221.zip`.

Previously, `EaGenerationOrchestrator.singleTableSchema(...)` copied the complete `recovery.warnings` metadata from the 356-table EA model into **every** single-table DDL model. The SQL issue catalog then rendered all 18 `EA_FK_ASSOCIATION_CONFLICT` findings in each DDL file, including `XCIF.GENDERS`, which has no such FK. The integrated `run-all` output had no corresponding EA issue summary.

Evidence from the original archive: 2,491 table scripts across seven engines had 44,712 nonlocal occurrences of the 18 model findings (6,390 each for six engines and 6,372 for SQL Server). Six `run-all` scripts contained zero of these findings; SQL Server `run-all` was already blocked for an unrelated type mismatch.

## Changes in this delta

- **`EaGenerationOrchestrator.singleTableSchema`**: preserve source metadata but filter `recovery.warnings` entries that explicitly carry `|table=<another table>`. Exact case-insensitive table-name/qualified-name matching is used; no prefix matching. Messages without table ownership remain available as global findings.
- **`EaGenerationOrchestrator.writeEaRunAll`**: append the full set of `EA_*` import/recovery validation findings to each generated run-all as non-executable `--` SQL comments, after deployment guards. The original Canonical JSON and input schema metadata retain every finding unchanged.
- **New regression test**: `EaPerTableValidationScopeRegressionTest`, covering table scoping and output preservation for Oracle, PostgreSQL, DB2 LUW, DB2 z/OS, MySQL, MariaDB, and SQL Server.
- **New acceptance tools**: targeted Windows CMD runner and offline 7-DBMS ZIP audit tool.

**Not changed**: parser association conflict handling, PK/FK inference, logical-to-physical conversion, SQL dialects, physical DDL text, Glossary data, UI, database connectivity, SQL Server FK type validation, migration behavior, and release data files.

## Apply safely on Windows

1. Keep a backup of the current Git working tree. Verify you have the **2026-11-14 09:49** source baseline or review the modified source manually before overwriting an independently changed `EaGenerationOrchestrator.java`. The original baseline file SHA-256 is `be16e173a1b684755c94a6ace9d4390a86f3a4dce4e718cf2a19aaba2e8a7ee4`.
2. Extract the Delta ZIP into `E:\Git\schema-forge` (preserving relative paths). Do **not** extract the previous full-source archive over your working tree.
3. Run the targeted tests; they do not require the unrelated missing `docs/samples/ea/ea-sample.xml` fixture:

```cmd
cd /d E:\Git\schema-forge
call scripts\accept-ea-validation-scope-20261114.cmd
```

Equivalent Maven invocation:

```cmd
mvnw.cmd -Dtest=EaPerTableValidationScopeRegressionTest,DdlIssueRenderingTest,EnterpriseArchitectFkAssociationRecoveryTest test
```

4. Stop the old Backend (`Ctrl+C`), then restart it using `mvnw.cmd -DskipTests spring-boot:run` after the targeted tests pass. Regenerate the EA package from `Bank_Mellat_Customer_EA_XMI_1_1_Matched_v0_6.xml` with **all seven platforms** selected. Old output archives are immutable: re-generation is required to see changes.
5. Verify the newly generated archive:

```cmd
py -3 scripts\verify-ea-validation-scope-20261114.py "D:\path\to\new-schemaforge-ea.zip"
```

For the Customer v0.6 reproduction, expected results:

| Check | Expected after regeneration |
|---|---|
| 356-table physical schema (6 unaffected DBMS) | 356 DDL files each |
| SQL Server with pre-existing type mismatch | 355 DDL files and no run-all, until independently fixed |
| Nonlocal EA FK findings in per-table DDLs | **0 across all 2,491 files** |
| `XCIF.GENDERS` FK association conflict comments | **0 in each DBMS** |
| Each owner table's DDL | Own `EA_FK_ASSOCIATION_CONFLICT` only |
| Every generated `run-all` | All **18** EA FK association conflict comments |
| Canonical JSON, original schema metadata | All 18 actual model conflicts retained |

If `py -3` is unavailable, use `python` with the same script path. The audit script exits nonzero on any nonlocal EA issue, GENDERS leakage, missing non-SQLServer run-all, or unexpected number of model FK conflict comments in generated run-all.

## Open issues unaffected by this fix

- The 18 real ambiguous FK operation/association collisions in the source XMI remain unresolved and must not be guessed by the parser.
- Other source-model discrepancies found previously (including associations lacking operations, references to wrong parent key columns, and duplicate unique constraints) remain open.
- SQL Server's `LEGAL_ENTITY_INCORPORATION_REQUESTS` FK type mismatch still blocks that table and its integrated script.
- Successful SQL generation is not evidence of execution on a live DBMS or physical-model design approval.

## Verification note

The patch is source-grounded and the table-scope filter was compiled and exercised with an isolated JDK 21 harness. The previous generated ZIP was audited and failed the acceptance tool with the expected 44,712 nonlocal occurrences. The full Maven/JUnit suite cannot be executed in the authoring container because the Maven executable and artifact dependencies are unavailable; final acceptance requires running the included targeted Maven test on the Windows source tree and auditing a freshly regenerated package.


## R2 acceptance correction (2026-11-14)

The acceptance script now checks the patched source and invokes Maven with `clean` before targeted regression. Earlier testCompile could not see `recoveryWarningsForTable(String, Table)` because the main class was not recompiled or not replaced during extraction.
