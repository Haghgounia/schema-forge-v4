# UI-R2 — Workflow UX Improvements

Scope: static client-side workflow improvements on top of the accepted UI-R1 delta.

- Database Auditing: client-side severity, rule-family, and code/path/message filters with result counts and reset; JSON download remains the full, unfiltered evidence result. Existing target binding, read-only plan, acknowledgement, and cohort verification remain in place.
- Generation: pre-submit review of source type, input filename, platform list, schema, audit fields, timestamps and identity selection. No new endpoint or credential persistence.
- Glossary Admin: explicit bulk operation scope and warning that affected counts are not available before execution through existing contract; existing BULK typed confirmation and modal confirmation retained.

Acceptance (Windows CMD):
```
cd /d E:\Git\schema-forge\ui
npm ci
npm run typecheck
npm run test
npm run build
```

Scope boundaries: no Java, REST, H2, dependency, or DBMS mutations. Filtered UI results never alter downloaded evidence.

Local validation: Node 22 `node --test tests/ui-r2-contract.test.mjs`: 3 pass / 0 fail. A full `npm run typecheck` was blocked by incomplete local node_modules (`vite/client` missing); unmodified local dependencies also caused three missing-package failures in the full suite. This does not demonstrate a source regression; verify with `npm ci` on the acceptance machine before closing UI-R2. No complete Vite build claim is made.
