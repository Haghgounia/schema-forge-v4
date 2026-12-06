# SchemaForge V4 - Test Performance R2.3 Closure

**Date:** 2026-11-17  
**Decision:** CLOSE - NO PRODUCTION CODE CHANGE (evidence/risk stop criterion)  
**Prior milestone:** R2.2.2 (profiling working and 1,100-test full regression accepted in provided logs)

## Scope and evidence

Inspected the actual `GlossaryReportWriter` R2.2.2 source overlay, `GlossaryCandidateRegistrationService`, `GlossaryReviewService`, and `GlossaryAutomaticCandidateRegistrationTest` from the supplied project archive, plus three profiling runs in `phases-0[1-3](2).csv`, `phase-medians.csv`, `phase-totals.csv`, and three Maven logs. The source archive predates the user's locally applied R2.2.2; the overlay represents the most recent patch provided in this conversation, not a freshly exported current full repository.

All three targeted runs passed 12 tests, 0 failures, 0 errors. The previously supplied full regression log reports 1,100 tests with 0 failures/errors and 14 skipped. No new full Maven execution was run in this review environment.

## Measured target-suite times

| Test class | Run 1 | Run 2 | Run 3 | Median |
|---|---:|---:|---:|---:|
| GlossaryAutomaticCandidateRegistrationTest | 3.373 s | 3.247 s | 3.015 s | 3.247 s |
| GlossaryXlsxExportAndSpellingTest | 4.231 s | 5.245 s | 4.884 s | 4.884 s |

## Candidate registration

Each profiling run contains 6 calls to `candidate.stage.registration`. Totals were 900.788, 919.681 and 812.071 ms. The first call alone was 836.656, 858.604 and 760.934 ms respectively, comprising ~93-94% of that phase's six-call total. This is a first-call dominated signature; it does **not** prove H2 connection setup is responsible. The phase includes spell-check classification and transaction registration, so attributing it entirely to database writes would be incorrect.

The implementation ensures positive dictionary evidence, no automatic approval, no resurrection of deleted/rejected terms, transactional writes, audit history, and concurrency safety. A speculative DB shortcut/caching approach could undermine those invariants.

## XLSX export

The 1,003-row XLSX export parent took 1,559.21, 1,914.90 and 2,075.19 ms. Serialization took 441.24, 434.21, 438.84 ms. Internal instrumentation does not fully account for the parent duration: residual ~630, ~647, ~1,025 ms across runs. These are wall-clock accounting differences, not demonstrated CPU bottlenecks. Parent and child phases must not be added together as independent work.

## Closure decision / exit criteria

- **15% faster target suite demonstrated?** No. R2.3 introduced no production optimization, and no before/after benchmark was performed.
- **Compelling safe implementation change demonstrated?** No. Hot spots are first-call-heavy and not causally isolated; XLSX residual time lacks attribution.
- **Functional stability maintained?** The accepted R2.2.2 baseline is unchanged by this closure.
- **Decision:** Stop performance tuning; return to product-delivery roadmap. Treat future performance work as a new, separately justified issue only if an SLO, CI duration threshold, or reproducible regression is observed.

## Governance

No Java, Maven, H2, glossary data, DBMS, SQL or test behavior changed. This delivery consists only of a release note under `docs/release/`, avoiding project-root hygiene violations. Keep R2.2.2 as the last functional patch and archive profiling CSVs as the benchmark evidence.
