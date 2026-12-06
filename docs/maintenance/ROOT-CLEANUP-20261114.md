# SchemaForge V4 — Root cleanup assessment (2026-11-14)

## Source and scope

Based on **`schema-forge-v4-2026-11-14-0848.zip`**, not a live inspection of the workstation at `E:\Git\schema-forge`. The archive has **921 regular file entries** and **12 files directly in the repository root** (the ZIP paths begin with `./`). The ZIP integrity check passed. No local Git index or uncommitted changes were available to inspect.

This operation is **relocation only**. It does not delete any files, rewrite source code, change `pom.xml`, modify the UI, access databases, run DDL, reset H2 or stage/commit Git changes.

## Keep in the root (7)

| File | Reason |
|---|---|
| `.gitignore` | Ignore rules for generated files and local secrets |
| `.gitlab-ci.yml` | GitLab build/deployment pipeline |
| `pom.xml` | Maven project definition |
| `mvnw`, `mvnw.cmd` | Maven wrappers for Linux/Windows |
| `README.md` | Main project documentation (may be reorganized separately) |
| `CHANGELOG.md` | Change history (may be reorganized separately) |

## Relocate from root (5)

| Source | Destination | Classification |
|---|---|---|
| `COL-R1-MANIFEST.json` | `docs/archive/patch-receipts/` | Historical patch receipt, **not current build manifest** |
| `CUSTOMER-XMI-PATCH-MANIFEST.json` | `docs/archive/patch-receipts/` | Historical patch receipt, **not current build manifest** |
| `README-COLLATERAL-DDL-PORTABILITY-R1.txt` | `docs/archive/patch-receipts/` | Patch installation note |
| `README-CUSTOMER-XMI-PREFLIGHT-R1.txt` | `docs/archive/patch-receipts/` | Patch installation note containing an obsolete local path |
| `V060-Oracle-JSON-Hotfix-Release-Notes.md` | `docs/releases/` | Historical release notes |

The five names did not appear as direct references in the scanned Java, XML, CI and project files (other than the historical manifests referencing their own README files). `pom.xml` and `.gitlab-ci.yml` did not reference the historical release manifests. Moving them does not appear to affect the known build entrypoints; run your normal build and tests after the move.

### Important: manifest drift is expected for old patch receipts

Against the uploaded ZIP's *current* file bytes, `COL-R1-MANIFEST.json` has **0/11** matching entries (**9 changed** and **2 absent**). `CUSTOMER-XMI-PATCH-MANIFEST.json` has **10/14** matching entries and **4 absent**. This is evidence that these files describe earlier patch baselines, **not evidence that current project code is corrupt**. Preserve these manifests for traceability instead of deleting them or using them to validate today's build.

## Application in the actual Git checkout

1. Extract the companion patch ZIP into `E:\Git\schema-forge`, preserving folder paths.
2. Preview, with no changes:

   ```cmd
   cd /d E:\Git\schema-forge
   call scripts\cleanup-root-20261114.cmd
   ```

3. If the preview matches expectations, apply:

   ```cmd
   call scripts\cleanup-root-20261114.cmd --apply
   git status --short
   ```

4. Run Maven/UI checks where dependencies are installed; examine the Git diff before staging. Git may report a removal at the old path plus a new untracked file at the new path, until staged.

The script refuses to overwrite an existing destination file. On subsequent runs, previously archived files are reported as already archived. If a candidate is absent, it is skipped. It requires `pom.xml` at the inferred root. **No `del`, `rmdir`, `git clean`, `git reset` or `git add` is used.**

## Separate ZIP packaging issue, not included in root cleanup

The uploaded source ZIP contains **no `scripts/` and no `docs/` tree**, even though the README and test instructions refer to these paths. The `ui/package.json` also invokes `ui/scripts/check-lazy-build.mjs` and `ui/scripts/dev-recover.mjs`, and both files are absent from this source ZIP. Packaging completeness should therefore be a **separate quality gate**; the cleanup script does not claim to restore all missing materials.
