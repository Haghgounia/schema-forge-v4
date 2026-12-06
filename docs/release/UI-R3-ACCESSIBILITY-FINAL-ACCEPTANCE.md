# SchemaForge V4 — UI-R3 Accessibility and Final Acceptance

Baseline: accepted UI-R2 on top of UI-R1, originating from `schema-forge-v4-2026-11-17-1617.zip` (UI 0.5.9).

## Scope and rationale

- Glossary Admin sensitive confirmations: replace manually trapped custom `div` with native HTML `<dialog>` and `showModal()`. The browser provides top-layer modal focus confinement and prevents interaction with the background. Escape/cancel resolves the existing Promise as false. Restore focus to the original button after closing, if still connected. Keep authorization, typed BULK gate, and all existing REST endpoints and confirmation texts.
- All routes: provide a keyboard-visible **skip to main content** button. Focus the main landmark when `hashchange` changes the route or Glossary tab, but not at initial page load. Preserve hash-based routes and lazy loading.
- High-risk forms: focus newly displayed errors in Auditing, Generation, and Glossary Admin, without globally redirecting focus from unrelated forms. Keep live status announcements.
- Auditing: associate the cohort textbox with its instruction and live count; label a focusable horizontally scrollable findings table; give the table an accessible caption; preserve direction for technical IDs and let free-form finding messages use automatic text direction.
- Generation: associate upload rules with file input and reflect out-of-limit selected file with `aria-invalid`.
- Glossary Bulk: associate the typed BULK control with explicit operation scope and reflect mistyped confirmation as invalid.
- Responsive/RTL: preserve the existing RTL root, add a scrollable narrow Glossary tab bar, focus-visible styling, mobile heading layout, directional isolation of technical review values, and forced-color support. Existing reduced-motion rule stays intact.

## Explicit boundaries

- No backend Java, Maven, REST, H2, SQL, database selection, or credentials logic modified.
- No new packages, storage, telemetry, remote asset fetch, or automatic permission bypass.
- No changes to generation inputs or audit result evidence payload. UI-R2 filters do not modify downloaded JSON.
- No hidden cross-session form persistence; files and secrets stay ephemeral.

## Verification in authoring environment

- R1/R2/R3 structural source-contract tests: 10 passed, 0 failed (R1=3, R2=3, R3=4).
- TSX syntax parser (global TypeScript 5.8.3): 6 modified TSX files passed, 0 syntax diagnostics.
- Local full Node suite: 79 passed, 4 failed because three JSZip-dependent test files could not resolve `jszip` (incomplete node_modules) and one test could not locate Java application.yml from the UI-only temporary checkout. These are environment limitations; the accepted UI-R2 run on Windows had 89/89 passing. R3 acceptance still requires a fresh Windows run.
- Full TypeScript typecheck and Vite production build: **not verified** locally (missing `vite/client` and other locally incomplete packages); run after `npm ci` on the Windows acceptance machine.
- Native dialog focus, browser keyboard behavior and mobile layout: **not verified in a functional browser session**. Structural Node tests do not prove WCAG conformance.

## Required Windows CMD acceptance

Extract into repository root, retaining directory paths, **on top of accepted UI-R2**:

```cmd
cd /d E:\Git\schema-forge\ui
npm ci
npm run typecheck
npm run test
npm run build
```

Then browser keyboard/visual checks:

1. Start at the home page: press Tab, reveal the skip button, press Enter/Space, ensure focus lands in main content and the URL hash does not change. Navigate between top-level sections and Glossary sub-tabs with keyboard; focus must move to the main landmark only when the route changes.
2. In Glossary Admin, open a Soft Delete, status-change, import-approved, or BULK confirmation. Verify native modal, focus on Cancel, Tab/Shift+Tab cannot leave the dialog, Escape means cancel, original control regains focus after closing. Verify cancel means zero mutation REST calls; confirmation retains existing server-side authorization and typed BULK condition.
3. Trigger visible errors for missing or invalid Audit/Generation/Glossary inputs and for a rejected REST operation. Verify the new error is focused/announced and does not leak secrets. Form fields must retain user-entered non-secret input as before.
4. Audit a deliberately pre-existing read-only object using explicit selected DB connection. Use keyboard to horizontally scroll the findings table, apply R2 filters, and confirm that downloaded JSON remains full/unfiltered.
5. Review at 320, 375, 600 and 1280px widths, including 200% browser zoom. Glossary tabs and tables must be scrollable without clipping essential controls. Check RTL Persian labels against LTR JDBC/schema identifiers.
6. If available, perform one Windows High Contrast/forced-color and one keyboard + screen reader (NVDA) smoke check. Confirm visible focus outline, meaningful control labels, and announced modal/error state.

Exit gate: TypeScript typecheck PASS, all UI Node tests PASS, Vite build + lazy-budget gate PASS, browser checks completed with no P0/P1 findings. After this gate, close the UI improvement track; record low-severity npm audit findings in dependency-maintenance backlog rather than forcing breaking upgrades.
