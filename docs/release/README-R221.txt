SchemaForge V4 R2.2.1 - source placement and observer wiring repair

Verified against supplied schema-forge-v4-2026-11-17-1418.zip.
Root cause: R2.2 files had been extracted under src/src/main, src/src/test, and src/scripts.
Maven compiles src/main/java and src/test/java and Python expects scripts/.

Apply: Extract THIS ZIP directly in E:\Git\schema-forge (overwrite the six existing/new paths).
Do not extract into E:\Git\schema-forge\src.

1) cd /d E:\Git\schema-forge
2) mvnw.cmd -Dtest=GlossaryAutomaticCandidateRegistrationTest,GlossaryXlsxExportAndSpellingTest test
3) python scripts\benchmark-glossary-tests.py --repeats 3
4) python scripts\summarize-glossary-phases.py --directory target\test-benchmark-r21 --require-internal
5) mvnw.cmd -Psf-full test

Expected: phase-medians.csv includes xlsx.stage.* and candidate.stage.*; 12 targeted
tests PASS per run. --require-internal fails if any stage is absent from any run.

No test skipped. No H2 modifications. Public production constructors retained.
Optional profiler observer changes are the R2.2 changes, relocated to actual source roots.
Do not copy src/src or src/scripts from the previous incorrectly extracted delta.
