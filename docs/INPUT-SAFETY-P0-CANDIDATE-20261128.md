# SchemaForge V4 - Input Safety P0 Candidate (2026-11-28)

## Baseline and release status

Baseline: `schema-forge-v4-2026-11-28-1209.zip` (4.0.1).
This is a review candidate, **not** an approved build. It is not evidence of successful Maven regression or live deployment on seven DBMS.

## What changed

1. `InputSqlSafetyValidator`: DBMS-scoped, source-independent preliminary screening of unknown CHECK references, unsupported JSON/EA expressions, unsafe DEFAULT/generated/index expressions, unsafe GRANTS, and unsupported GRANT capability. All seven platforms use the same entry point with the selected `Dialect`.
2. `DefaultCheckCompatibilityValidator`: a mathematically established conflict between an exact `DEFAULT` literal and an exact `CHECK IN` domain is `ERROR`, not `WARNING`. Compound checks or nonliteral defaults remain undecided (not guessed).
3. `GrantSqlPolicy`: allowlisted table privileges and simple principals, preventing raw user text from being concatenated into executable `GRANT` statements. Unsupported principal syntax requires review.
4. `DocumentGenerationOrchestrator`: Word and Legacy Word perform pre-render safety screening, isolate expected renderer exceptions per DBMS, withhold entire per-platform CREATE file on errors, forward validation to migration, and suppress optional CRUD for blocked DBMS. Independent canonical JSON and diagrams continue.
5. `EaGenerationOrchestrator`: EA per-table errors and platform safety findings are recorded; migration and integrated run-all use the augmented report. Review-only SQL is created per platform with blockers.
6. `MigrationArtifactProducer`: performs an independent safety preflight, including direct/legacy callers that passed a null validation report, and catches unsupported renderer errors in known rejection paths.
7. `DbaReviewSqlWriter`: writes comment-only `reports/input-safety/<dbms>/*.review.sql`, with issue code, object path and advisory text. The file never appears in `ddl/` or `migration/` and is recorded as `ISSUE_REPORT`.
8. Seven-DBMS negative and report-safety test classes added.

## Mandatory operating policy

- **Never** treat a source warning as proof that executable SQL is safe.
- Block the affected executable deployment unit when source correctness cannot be established; do not drop a required constraint or modify business values automatically.
- Review-only scripts contain SQL comments only. The original canonical metadata remains in `.schema.json` where parsing succeeded; the original source file is the authoritative evidence.
- For Word generation, the current artifact contract is one CREATE DDL per platform, so an ERROR blocks that entire platform CREATE artifact. EA has per-table CREATE DDL and can isolate individual tables. Additional per-table Word output is future work.

## Candidate check status

- PASS: Java parser syntax check of edited production and new test Java units, JDK 21.
- PASS: `javac` compilation of new validator/GRANT parser/review writer and modified `DdlGenerator` with an isolated stub for Spring's `@ConfigurationProperties` (not a full project build).
- PASS: standalone seven-DBMS smoke for missing CHECK column and malformed GRANTS; valid quoted literal semicolon remained accepted.
- PASS: standalone seven-DBMS mutation smoke for CHECK/DEFAULT/index unsafe SQL fragments and exact DEFAULT/CHECK conflict.
- PASS: review SQL generated comment-only; source issue and ArtifactLedger entry verified.
- PASS: candidate ZIP integrity and unified patch dry-run (`git apply --check`).
- NOT RUN: Maven full compilation/JUnit tests and all historical regression tests (Maven wrapper distribution/dependencies unavailable in this environment).
- NOT RUN: live DDL execution on Oracle, PostgreSQL, DB2 z/OS, DB2 LUW, SQL Server, MySQL, MariaDB.

## Required validation on Windows

From your normal project checkout, back up or commit current work and apply the patch to the exact baseline. Then:

```cmd
cd /d E:\Git\schema-forge
mvnw.cmd -Dtest=InputSqlSafetyValidator7DbmsTest,GrantSqlPolicyTest,DbaReviewSqlWriterTest,DefaultCheckCompatibilityValidatorTest test
mvnw.cmd -Dtest=EaPlatformSelectionAcceptanceTest,SchemaForgeEaPerTableOutputTest test
mvnw.cmd clean test
```

Do not promote this build or run newly generated SQL against real schemas without acceptance results and DBA review. If compilation or a regression test fails, the candidate must be repaired before integration.

## Explicit remaining P0/P1 gaps (not claimed as fixed)

- Raw file adapters (Word/Legacy Word/EA/XML/JSON) still contain parsing/domain-construction exception paths before the canonical validator; implement a lossless `ParseResult + InputFinding` pipeline and file-level error package.
- Cross-DBMS full semantic SQL grammar and version profiles are not yet implemented. `InputSqlSafetyValidator` is a conservative defense-in-depth checker, not a SQL parser or execution certification.
- Unexpected runtime faults (resource exhaustion, connection failures, package export) are not fully isolated; avoid converting programming bugs into misleading source-validation findings.
- Direct, non-orchestrated `DdlGenerator` consumers and some specialized execution paths need a common mandatory output gate, so the no-invalid-executable-output invariant can be proven across all entry points.
- Fully lossless raw source evidence, redaction/provenance, security-sensitive physical options and FK/PK/index semantics require further systematic validation.
- Seven-DBMS live/certified acceptance, including DB2 z/OS, remains outstanding.

Release gate: zero known unsafe executable artifacts; zero silent loss of PK/UK/FK/CHECK constraints; no unhandled input-caused 500 errors; per-platform deterministic findings; full regression and live execution evidence.
