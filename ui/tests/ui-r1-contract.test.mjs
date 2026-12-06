import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
const source = name => readFileSync(new URL(`../src/${name}`, import.meta.url), 'utf8');
test('draft preferences stay in memory and are restricted to non-sensitive choices', () => {
  const hook = source('useEphemeralDraft.ts');
  assert.match(hook, /new Map<string, unknown>/);
  assert.doesNotMatch(hook, /localStorage|sessionStorage|indexedDB/);
  for (const view of ['GenerationView', 'DiagramView']) {
    assert.match(source(`views/${view}.tsx`), /useEphemeralDraft/);
  }
  assert.doesNotMatch(source('views/ConformanceView.tsx'), /useEphemeralDraft/);
  assert.doesNotMatch(source('views/ConnectionsView.tsx'), /useEphemeralDraft/);
});
test('sensitive glossary operations use scoped, cancelable confirmations', () => {
  const view = source('views/GlossaryAdminView.tsx');
  assert.match(view, /useConfirmationDialog/);
  assert.match(view, /\{dialog\}/);
  assert.doesNotMatch(view, /window\.confirm/);
  const dialog = source('components/ConfirmDialog.tsx');
  assert.match(dialog, /role="alertdialog"/);
  assert.match(dialog, /aria-modal="true"/);
  assert.match(dialog, /event\.key === 'Escape'/);
});
test('shared form feedback and actions are wired into forms', () => {
  assert.match(source('views/CrudView.tsx'), /<FormActions/);
  for (const view of ['GenerationView', 'DiagramView', 'CrudView'])
    assert.match(source(`views/${view}.tsx`), /<FormStatus/);
  assert.match(source('components/FormStatus.tsx'), /role=\{kind === 'error' \? 'alert' : 'status'\}/);
});
