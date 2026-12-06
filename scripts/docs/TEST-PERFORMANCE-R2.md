# Test Performance R2 - Isolated in-memory H2 fixtures (candidate)

Base: SchemaForge v4 4.0.1, 2026-11-17 12:30 with Test Performance R1 applied.

## Changed
- `GlossaryAutomaticCandidateRegistrationTest`: file H2 -> per-method named H2 in-memory database.
- `GlossaryXlsxExportAndSpellingTest`: file H2 -> per-method named H2 in-memory database.
- `DB_CLOSE_DELAY=-1` maintains database across distinct JDBC connections inside each test method. A UUID-based name prevents cross-test sharing; JUnit Jupiter's default PER_METHOD lifecycle applies.
- No changes to production, Maven profiles, or fixture files.

## Not changed
- `GlossaryReviewWorkflowTest`, `GlossaryAtomicApprovalMigrationTest`, snapshot/persistence diagnostics retain file-backed H2 because they explicitly exercise reopen/persistence guarantees.
- All assertions, test methods, concurrent-registration test, and pagination test are retained.

## Validation commands (Windows CMD)
```
cd /d E:\Git\schema-forge
mvnw.cmd -Dtest=GlossaryAutomaticCandidateRegistrationTest,GlossaryXlsxExportAndSpellingTest test
mvnw.cmd -Psf-fast test
mvnw.cmd -Psf-full test
python scripts\surefire-timing-report.py --top 30 --csv target\surefire-r2-timings.csv
```

## Acceptance gates
1. Both selected classes PASS, 0 Failures and 0 Errors; compare method/test counts with baseline.
2. `sf-full` PASS with no drop in the count of executed tests (accounting for previously skipped tests).
3. Compare total Maven duration and individual suite durations against baseline (Candidate 22.86 s; Xlsx 15.77 s; Full 231 s). These are observed baselines, **not** predicted new results.
4. Run the two selected classes twice in the same Maven/JVM test launch where feasible; ensure no H2 name collision, deadlock or unintended state sharing.
5. Retain file-backed durability tests. Do not turn on parallel JUnit without an isolation audit.

## Scope limitation
The current environment could not execute the Maven suite; this is a source-reviewed candidate and remains TEST PENDING. In-memory H2 is not a substitute for file persistence tests.
