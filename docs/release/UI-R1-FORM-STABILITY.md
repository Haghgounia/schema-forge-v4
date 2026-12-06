# SchemaForge V4 — UI-R1 Form Stability Delta

Source baseline: `schema-forge-v4-2026-11-17-1617.zip` (UI package 0.5.9)

## Scope

- Introduce `useEphemeralDraft` for **non-sensitive** Generation and Diagram form preferences. Drafts survive React navigation/remount during the current page lifetime only. They do not survive a page reload.
- Never store JDBC credentials, admin keys, connection tokens, files, Blob results, or server responses in the draft store. File inputs **must be selected again** on returning to a page.
- Keep existing connection-change resets in `ConformanceView`, `CrudView`, and `DiagramView`. Those fields remain intentionally scoped to the currently selected DBMS target; this delta does not persist live-target schema/table inputs across navigation.
- Add reusable `FormStatus` for error/success announcements and `FormActions` for busy/disabled semantics. Adopt in Generation, CRUD, Diagram, Conformance, and Glossary management as applicable.
- Replace browser-native `window.confirm` for all high-impact Glossary Admin operations with a shared cancelable `role=alertdialog`, Escape handling, focus cycling, explicit cancel and confirmation. Preserve both existing checks for direct status changes, and preserve the typed `BULK` gate.
- No Java, Maven, REST contract, permissions, database migration, nor business-rule changes.

## Intentional exclusions / follow-ups

- There is no browser persistence. Reloading a page clears all drafts.
- In-progress uploads and admin credentials are never preserved.
- Full unsaved-change navigation guards and cross-view draft management remain outside this initial low-risk delta.
- End-to-end focus handling should be verified in a real browser, particularly mobile and screen-reader behavior.

## Validation performed in authoring environment

- TypeScript syntax transpilation of all modified TS/TSX modules: PASS.
- `node --test tests/ui-r1-contract.test.mjs`: 3/3 PASS.
- Existing `npm run test`: 70 pass, 3 fail because installed dependencies were unavailable (`ERR_MODULE_NOT_FOUND`). This is an **environment dependency problem**, not evidence of a passing complete suite.
- `npm ci --offline`: blocked because `vite-8.3.5.tgz` was not cached.
- `npm ci` online: npm exit-handler error; incomplete installation.
- Full `npm run typecheck` / `npm run build`: NOT VERIFIED in authoring environment, because `vite/client` type definitions were missing.

## Windows CMD acceptance commands

After extracting the delta into `E:\Git\schema-forge` from repository root:

```cmd
cd /d E:\Git\schema-forge\ui
npm ci
npm run typecheck
npm run test
npm run build
```

Then browser smoke-check:

1. Change Generation type, Schema, audit fields, and timestamp semantics; navigate to another section and back. Verify non-sensitive preferences persist but file upload must be reselected.
2. Change Diagram file-mode options; navigate away and back and verify options persist. Never reuse a previously selected upload.
3. Switch the active metadata connection; verify that CRUD/Conformance/Diagram live-target fields are reset/revalidated against the new DBMS, rather than carrying over an old table.
4. In Glossary Admin, test cancel, Escape, Tab/Shift+Tab, and confirm for Soft Delete, approved/rejected direct changes, import status, and BULK; ensure canceled operations make **no** REST mutation request.
5. Verify FormStatus error messages are announced and duplicate-submit controls disable during `busy`.

Recommended acceptance gate: zero TypeScript errors, complete UI test suite PASS, Vite build PASS, and browser smoke checks PASS. The Delta is **delivered for acceptance**, not represented as fully verified in the authoring environment.
