# SchemaForge V4 - R2.1 Test Phase Profiling

Base: SchemaForge 4.0.1 with R1 profiles and R2 H2 In-Memory fixture delta applied.

## Contents
- `TestPhaseProfiler.java` (test source only): opt-in, nanosecond-duration recording to a CSV file.
- Two instrumented regression classes: `GlossaryAutomaticCandidateRegistrationTest` and `GlossaryXlsxExportAndSpellingTest`.
- `scripts/benchmark-glossary-tests.py`: repeat Maven test cohort 3+ times and compute median and min/max per suite.

## Apply
Copy archive contents to the project root, preserving paths. Back up modified Java tests first.

## Run on Windows
```
cd /d E:\Git\schema-forge
python scripts\benchmark-glossary-tests.py --repeats 3
```
This writes `target\test-benchmark-r21\median-timings.csv`, `suite-timings.csv`, `phases-01.csv` through `phases-03.csv`, and `maven-01.log` through `maven-03.log`.

## Interpret
- Candidate stage: `candidate.report.write` measures actual report generation; `candidate.report.readSummary` measures JSON readback.
- XLSX stage: `xlsx.fixture.import1003` measures bulk insert; `xlsx.export1003` measures workbook serialization; `xlsx.parseWorkbook` measures loading workbook bytes; `xlsx.mvc.export` measures endpoint execution.
- Remaining time per suite is **not** automatically equivalent to H2 startup. It includes test setup, repository operations, assertions, JVM overhead, and other uninstrumented work.
- Re-run baseline version under matched conditions for causal A/B comparison; timing across only one run is insufficient.
- The property is disabled by default and the helper does not create output in routine Maven test runs.
- Do not run concurrent benchmark sessions against the same `target/surefire-reports` directory.

## Acceptance
1. Two suites: 12 tests, zero failures/errors.
2. Full suite: 1100 tests, same number of skipped tests, zero failures/errors.
3. Compare medians across 3+ iterations. Accept performance claim only if the improvement is repeatable under matched workload and environment.
4. No changes to Production or application H2 lifecycle.
