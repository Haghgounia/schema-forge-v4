import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
const source = filename => readFileSync(new URL(`../src/views/${filename}`, import.meta.url), 'utf8');
test('audit findings can be filtered client-side without changing read-only request contract', () => {
  const page = source('ConformanceView.tsx');
  assert.match(page, /visibleFindings = findings\.filter/);
  assert.match(page, /setSeverityFilter\('ALL'\)/);
  assert.match(page, /setFamilyFilter\('ALL'\)/);
  assert.match(page, /setFindingQuery\(''\)/);
  assert.match(page, /coreApi\.selectedConformance\(\{scope, schema, table, tables: requestedTables\}\)/);
  assert.match(page, /getActiveMetadataConnection\(\)\?\.token !== requestToken/);
  assert.match(page, /JSON\.stringify\(result, null, 2\)/);
});
test('generation exposes a non-mutating pre-submit review of existing parameters', () => {
  const page = source('GenerationView.tsx');
  assert.match(page, /بازبینی قبل از تولید/);
  assert.match(page, /platforms\.join\(', '\)/);
  assert.match(page, /coreApi\.generate\(\{ file, source, schema, platforms, auditFields, timestampSemantics, primaryKeyAsIdentity: identity \}\)/);
});
test('glossary bulk scope is explicit but existing authorization and confirmation remain mandatory', () => {
  const page = source('GlossaryAdminView.tsx');
  assert.match(page, /دامنه تغییر گروهی/);
  assert.match(page, /bulkCode !== 'BULK'/);
  assert.match(page, /await ask\(`/);
  assert.match(page, /glossaryApi\.bulkStatus\(adminKey/);
});
