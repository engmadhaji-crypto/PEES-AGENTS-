'use strict';
const assert = require('node:assert/strict');
const { createAssistant, validateProposal } = require('../ai-assistant');

const originalFetch = global.fetch;
let document = { company: { name: 'PESS' }, clients: [{ id: 1, name: 'عميل اختبار', credit: 0, phones: [], calls: [], contracts: [] }], tables: [], audit: [] };
let revision = 1;
const assistant = createAssistant({
  apiKey: 'test-key', secret: 'test-secret',
  readAll: () => document,
  currentRev: () => revision,
  writeAll: next => { document = next; revision += 1; return revision; }
});

global.fetch = async (_url, options) => {
  const request = JSON.parse(options.body);
  const prompt = request.contents[0].parts[0].text;
  const output = prompt.includes('أضف عميلاً')
    ? { kind: 'add_client', explanation: 'إضافة عميل', missing: [], fields: { name: 'عميل جديد', credit: 0, phones: [] }, confirmationText: 'تأكيد إضافة العميل' }
    : { answer: 'العميل موجود في السجل.', facts: ['معرّف العميل 1'], missing: [], sources: ['client:1'] };
  return { ok: true, text: async () => JSON.stringify({ candidates: [{ content: { parts: [{ text: JSON.stringify(output) }] } }] }) };
};

(async () => {
  const answer = await assistant.answer('ما حالة عميل اختبار؟');
  assert.equal(answer.answer, 'العميل موجود في السجل.');
  const proposalResponse = await assistant.propose('أضف عميلاً باسم عميل جديد', { role: 'staff' });
  assert.equal(proposalResponse.proposal.kind, 'add_client');
  assert.ok(proposalResponse.confirmationToken);
  const committed = assistant.commit(proposalResponse.confirmationToken, true, 'staff');
  assert.equal(committed.proposal.kind, 'add_client');
  assert.equal(document.clients.length, 2);
  assert.throws(() => assistant.commit(proposalResponse.confirmationToken, true, 'staff'), /stale|changed|invalid|expired/i);
  assert.equal(validateProposal({ kind: 'add_client', fields: {}, missing: [] }, document).missing.includes('اسم العميل'), true);
  global.fetch = originalFetch;
  console.log('ai-assistant: query, proposal, signed confirmation and stale protection passed');
})().catch(error => { global.fetch = originalFetch; console.error(error); process.exitCode = 1; });
