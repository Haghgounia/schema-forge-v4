# SchemaForge V4 — R2.2.2 clean placement and rebuild

This delta fixes packaging hygiene from R2.2.1: no README-R221.txt at repo root.
It also provides a fail-fast static check of instrumentation placement.

From Windows CMD in E:\Git\schema-forge, extract this archive **directly into project root**, preserving paths and overwriting prior files. Do not extract into src/.

```
cd /d E:\Git\schema-forge
if not exist docs\release mkdir docs\release
if exist README-R221.txt move /Y README-R221.txt docs\release\README-R221.txt
python scripts\check-glossary-profiling-wiring.py
mvnw.cmd -Dtest=GlossaryAutomaticCandidateRegistrationTest,GlossaryXlsxExportAndSpellingTest clean test
python scripts\benchmark-glossary-tests.py --repeats 3
python scripts\summarize-glossary-phases.py --directory target\test-benchmark-r21 --require-internal
mvnw.cmd -Psf-full test
```

The static check confirms source presence but cannot prove runtime recording; the --require-internal benchmark gate does that.
Existing nested src/src and src/scripts copies are not used by Maven or the new script. They may be deleted separately after verifying they contain only accidentally extracted copies.
