import assert from 'node:assert/strict';
import { test } from 'node:test';
import { coreApi } from '../src/coreApi.ts';

function response(value) {
  return new Response(JSON.stringify(value), {status: 200, headers: {'Content-Type': 'application/json'}});
}

test('logical XMI inspection is a separate read-only multipart endpoint', async (t) => {
  const original = globalThis.fetch;
  t.after(() => { globalThis.fetch = original; });
  let request;
  globalThis.fetch = async (url, init) => {
    request = {url, init};
    return response({contract:'schemaforge-ea-xmi-preflight/v1', modelKind:'LOGICAL_UML_NONPHYSICAL',
      physicalTableCount:0, umlClassCount:356, canAttemptDdlGeneration:false});
  };
  const file = new File(['<xmi:XMI/>'], 'bank-model.xmi', {type:'application/xml'});
  const result = await coreApi.inspectEaXml(file);
  assert.equal(result.canAttemptDdlGeneration, false);
  assert.equal(request.url, '/api/v1/generate/ea-xml/inspect');
  assert.equal(request.init.method, 'POST');
  assert.equal(request.init.body.get('file').name, 'bank-model.xmi');
  assert.equal(request.init.headers.has('Content-Type'), false);
});

test('EA generation surfaces only a bounded documented parser diagnosis on HTTP 400', async (t) => {
  const original = globalThis.fetch;
  t.after(() => { globalThis.fetch = original; });
  globalThis.fetch = async () => new Response(JSON.stringify({
    contract: 'schemaforge-rest-error/v1', code: 'INVALID_REQUEST',
    message: 'EA XMI 2.1 connector mapping missing: FK_IDENTITY_LINKS_PRINCIPAL_1',
  }), {status: 400, headers: {'Content-Type': 'application/json'}});
  await assert.rejects(coreApi.generate({
    source: 'ea-xml', file: new File(['x'], 'iam.xmi'), platforms: ['oracle'],
    auditFields: 'source', timestampSemantics: 'source',
  }), (error) => error.status === 400
    && error.message.includes('FK_IDENTITY_LINKS_PRINCIPAL_1'));
});

test('EA generation rejects arbitrary backend error disclosure', async (t) => {
  const original = globalThis.fetch;
  t.after(() => { globalThis.fetch = original; });
  globalThis.fetch = async () => new Response(JSON.stringify({
    contract: 'schemaforge-rest-error/v1', code: 'INVALID_REQUEST',
    message: 'jdbc:oracle:thin:password=DO_NOT_SHOW',
  }), {status: 400, headers: {'Content-Type': 'application/json'}});
  await assert.rejects(coreApi.generate({
    source: 'ea-xml', file: new File(['x'], 'iam.xmi'), platforms: ['oracle'],
    auditFields: 'source', timestampSemantics: 'source',
  }), (error) => error.status === 400
    && !error.message.includes('DO_NOT_SHOW')
    && error.message.includes('فیلدهای ورودی'));
});

test('preflight UI labels UML ownedRule separately from EA physical operations', async () => {
  const fs = await import('node:fs/promises');
  const src = await fs.readFile(new URL('../src/views/GenerationView.tsx', import.meta.url), 'utf8');
  assert.match(src, /UML ownedRule:\s*\{eaInspection\.umlConstraintCount\}/);
  assert.match(src, /قیود PK\/UK\/FK\/CHECK/);
});

test('preflight UI distinguishes logical tables from no detected physical tables', async () => {
  const fs = await import('node:fs/promises');
  const src = await fs.readFile(new URL('../src/views/GenerationView.tsx', import.meta.url), 'utf8');
  assert.match(src, /Logical EA Tables:\s*\{eaInspection\.logicalTableCount \?\? 0\}/);
  assert.match(src, /report\.modelKind === 'LOGICAL_UML_NONPHYSICAL'/);
  assert.match(src, /eaPreflightBlockedMessage\(preflight\)/);
  assert.match(src, /eaPreflightBlockedMessage\(report\)/);
});
