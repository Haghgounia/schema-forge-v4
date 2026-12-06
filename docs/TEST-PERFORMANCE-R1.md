# SchemaForge V4 - Test Performance R1 (opt-in)

## Scope and invariants

- Default `mvnw.cmd test` / `mvnw.cmd clean test`: **unchanged**.
- No tests, fixtures, assertions or production code are removed or disabled.
- `sf-fast` is a **curated subset**, not a proof of overall regression coverage.
- `sf-corpus` is an explicit diagnostic/corpus subset; tests that require external XMI may still be skipped when configuration is absent.
- `sf-full` is an alias that preserves the default selection, not an all-IT/live command.
- Existing `sqlserver-live`, `db2luw-live`, `db2zos-live` profiles are untouched. Do not combine `sf-fast` with other Surefire-selection profiles without inspecting the effective POM.

## Windows CMD examples

From `E:\Git\schema-forge`:

```cmd
mvnw.cmd -Psf-fast test
mvnw.cmd -Psf-corpus test
mvnw.cmd -Psf-full test
mvnw.cmd test
python scripts\surefire-timing-report.py --top 30 --csv target\surefire-timings.csv
```

For the actual Customer corpus, add the existing `-Dschemaforge.ea.customer.xmi="..."` argument. Where appropriate, explicitly select a single test using `-Dtest=ClassName` without running `clean` on repeat invocations.

## Baseline comparison

Run a **full baseline** first, archive the Surefire XML report folder, then measure selected fast/corpus gates under the same Java, machine, dependency cache, and source revision. Compare total wall-clock separately from summed test-suite seconds. A `clean` rebuild includes production and test compilation, and may dominate short test runs.

Keep the default test gate as release/merge protection until CI proves that the curated subset is adequate. Do not drop database or model safety tests based on duration alone.
