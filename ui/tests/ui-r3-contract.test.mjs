import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
const source = name => readFileSync(new URL(`../src/${name}`, import.meta.url), 'utf8');

// These are source-contract guards, not substitutes for keyboard/screen-reader browser testing.
test('Glossary confirmation uses a native modal with cancel, close and focus return', () => {
  const code = source('components/ConfirmDialog.tsx');
  assert.match(code, /<dialog ref=\{modalRef\}/);
  assert.match(code, /role="alertdialog"/);
  assert.match(code, /aria-modal="true"/);
  assert.match(code, /modal\.showModal\(\)/);
  assert.match(code, /modal\.close\(\)/);
  assert.match(code, /cancelRef\.current\?\.focus\(\)/);
  assert.match(code, /returnFocus\?\.isConnected/);
  assert.match(code, /returnFocus\.focus\(\{preventScroll: true\}\)/);
  assert.match(code, /onCancel=\{event => \{event\.preventDefault\(\); onDecision\(false\);\}\}/);
  assert.match(code, /event\.key === 'Escape'/);
  assert.match(code, /resolver\.current\?\.\(false\)/);
  assert.doesNotMatch(code, /window\.confirm|sessionStorage|localStorage/);
});

test('hash routing preserves navigation semantics and offers keyboard skip and route focus', () => {
  const app = source('App.tsx');
  assert.match(app, /className="skip-link"/);
  assert.match(app, /onClick=\{\(\) => mainRef\.current\?\.focus\(\)\}/);
  assert.match(app, /previousRoute\.current !== nextRoute/);
  assert.match(app, /mainRef\.current\?\.focus\(\{preventScroll: false\}\)/);
  assert.match(app, /<main ref=\{mainRef\} id="main-content" tabIndex=\{-1\}/);
  assert.match(app, /window\.location\.hash = hash/);
  assert.match(app, /setActiveMetadataConnection\(selection\)/);
  assert.match(app, /key=\{route\.tab\}/);
});

test('high-impact forms focus errors and connect technical hints with controls', () => {
  const status = source('components/FormStatus.tsx');
  assert.match(status, /focusOnError = false/);
  assert.match(status, /noticeRef\.current\?\.focus\(\)/);
  assert.match(status, /tabIndex=\{focusOnError && kind === 'error' \? -1 : undefined\}/);
  assert.match(status, /role=\{kind === 'error' \? 'alert' : 'status'\}/);
  const audit = source('views/ConformanceView.tsx');
  assert.match(audit, /aria-busy=\{busy\}/);
  assert.match(audit, /aria-describedby="audit-table-list-help audit-table-list-count"/);
  assert.match(audit, /role="region" tabIndex=\{0\} aria-label="Audit findings table"/);
  assert.match(audit, /<caption className="sr-only">/);
  assert.match(audit, /<FormStatus kind="error" message=\{error\} focusOnError/);
  assert.match(audit, /JSON\.stringify\(result, null, 2\)/);
  const generation = source('views/GenerationView.tsx');
  assert.match(generation, /aria-describedby="generation-file-help" aria-invalid=/);
  assert.match(generation, /<FormStatus kind="error" message=\{error\} focusOnError/);
  const glossary = source('views/GlossaryAdminView.tsx');
  assert.match(glossary, /id="bulk-scope-risk"/);
  assert.match(glossary, /aria-describedby="bulk-scope-risk"/);
  assert.match(glossary, /aria-invalid=\{Boolean\(bulkCode && bulkCode !== 'BULK'\)\}/);
  assert.match(glossary, /<FormStatus kind="error" message=\{error\} focusOnError/);
  assert.match(glossary, /bulkCode !== 'BULK'/);
});

test('RTL, mobile scrolling, high-contrast and reduced-motion support remain explicit', () => {
  const css = source('styles.css');
  assert.match(css, /\.sf-confirm-dialog::backdrop/);
  assert.match(css, /\.skip-link:focus-visible/);
  assert.match(css, /\.glossary-subnav\s*\{[^}]*overflow-x:auto/s);
  assert.match(css, /\.table-scroll\[role="region"\]:focus-visible/);
  assert.match(css, /@media \(max-width:600px\)/);
  assert.match(css, /@media \(forced-colors: active\)/);
  assert.match(css, /@media \(prefers-reduced-motion: reduce\)/);
  assert.match(source('views/ConformanceView.tsx'), /dir="auto">\{finding\.message\}/);
  assert.match(source('App.tsx'), /className="app-shell" dir="rtl"/);
});
