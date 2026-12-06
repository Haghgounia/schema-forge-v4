# SchemaForge V4 — R2.2 Fine-Grained Glossary Profiling

## Base and status

Apply **after R1 + R2 + R2.1** on SchemaForge v4 4.0.1. This is a profiling delta, **NOT** a validated performance improvement. No test is removed or disabled. Maven execution has not been performed in the authoring environment; local acceptance is required.

## Design and production-safety note

Two production classes are changed **only** to accept optional, package-private timing observers; existing public constructors retain their existing contracts and pass a `null` observer. No SQL, file format, validation policy, or business-rule flow is intentionally changed. Unlike R2.1, this delta **does edit production source** to obtain timings within the actual export/write path; review the source diffs accordingly. A very small, unquantified `nanoTime` overhead remains inside the methods even without an observer. The instrumentation is not an optimization.

Production classes:

- `GlossaryXlsxExporter`: `xlsx.stage.workbook.setup`, `xlsx.stage.repository.search` (one per page), `xlsx.stage.rows.populate` (one per page), `xlsx.stage.summary`, `xlsx.stage.serialize`, `xlsx.stage.dispose`.
- `GlossaryReportWriter`: `candidate.stage.lexicon`, `candidate.stage.scan.classify`, `candidate.stage.csv`, `candidate.stage.registration`, `candidate.stage.summary.ledger`.

Test classes: both R2.1 tests are updated to enable the observer **only** when `schemaforge.test.phaseCsv` is set. `TestPhaseProfiler` adds an optional `observer()` adapter. Normal test runs do not generate phase CSV files. Existing R2.1 outer timings remain intact.

The observer measures `workbook.write` but excludes `SXSSFWorkbook` constructor and finally-closing from that subphase; the outer `xlsx.export1003` includes the full path. Similarly, `candidate.report.write` includes all inner report phases and any unmeasured operations. **Do not sum nested timings with outer timers**. Repeated page phases and repeated report invocations are aggregated in the summary script.

## Installation

Copy the ZIP contents onto `E:\\Git\\schema-forge` preserving relative paths, after backing up affected files. It contains **two production Java files, three test Java files, a new CSV summarizer script, and this documentation**.

## Windows acceptance commands

```cmd
cd /d E:\Git\schema-forge

mvnw.cmd -Dtest=GlossaryAutomaticCandidateRegistrationTest,GlossaryXlsxExportAndSpellingTest test

python scripts\benchmark-glossary-tests.py --repeats 3
python scripts\summarize-glossary-phases.py --directory target\test-benchmark-r21

mvnw.cmd -Psf-full test
```

Expected: first command 12 tests, 0 failures/errors; full suite same baseline test count and skipped count; new `target\\test-benchmark-r21\\phase-medians.csv` and `phase-totals.csv` include all stage phases with `observed_runs=3`. Verify that all 12 tests still run and no output or behavior changes. For comparative measurement use repeated A/B against an identical environment (cold compilation excluded from timing), not an unmatched Full versus isolated run.

## Interpretation / next decision

Check the median of `xlsx.stage.serialize` vs `xlsx.stage.rows.populate`, `xlsx.stage.repository.search`, and `xlsx.stage.dispose`. Check first invocation of `candidate.stage.lexicon`, `candidate.stage.scan.classify`, and `candidate.stage.registration`. The current `phase-medians.csv` is from R2.1 and does **not** contain the R2.2 stage phases; rerun Benchmark after applying this delta.

Do not claim improvements before matched run comparisons. Do not disable persistence-specific H2 tests, schema validation, or artifact contract coverage.
