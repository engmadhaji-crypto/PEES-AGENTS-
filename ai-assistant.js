'use strict';

const crypto = require('node:crypto');

const DEFAULT_MODEL = process.env.GEMINI_MODEL || 'gemini-2.5-flash';
const MAX_CONTEXT_CHARS = 140000;
const PROPOSAL_TTL_MS = 10 * 60 * 1000;

function finite(value, fallback = 0) {
  const n = Number(value);
  return Number.isFinite(n) ? n : fallback;
}

function normalize(value) {
  return String(value == null ? '' : value).trim().toLocaleLowerCase('ar');
}

function tokens(text) {
  return normalize(text).split(/[^\p{L}\p{N}_+-]+/u).filter(x => x.length >= 2);
}

function withoutSensitiveAssets(value) {
  if (Array.isArray(value)) return value.map(withoutSensitiveAssets);
  if (!value || typeof value !== 'object') return value;
  const out = {};
  for (const [key, item] of Object.entries(value)) {
    if (/^(logo|stamp|sign|signature|image|photo)$/i.test(key)) continue;
    if (typeof item === 'string' && item.length > 8000) continue;
    out[key] = withoutSensitiveAssets(item);
  }
  return out;
}

function searchableClient(client) {
  return [
    client.name,
    ...(client.phones || []).flatMap(p => [p.n, p.l]),
    ...(client.calls || []).flatMap(c => [c.date, c.type, c.result, c.note]),
    ...(client.contracts || []).flatMap(k => [k.id, k.items, k.sub, k.type, k.date, k.note, ...(k.payments || []).flatMap(p => [p.date, p.method, p.ref, p.note])])
  ].join(' ');
}

function makeContext(document, question) {
  const clean = withoutSensitiveAssets(document || {});
  const queryTokens = tokens(question);
  const clients = Array.isArray(clean.clients) ? clean.clients : [];
  const relevant = queryTokens.length
    ? clients.filter(client => {
        const text = normalize(searchableClient(client));
        return queryTokens.some(token => text.includes(token));
      })
    : clients;
  const selected = relevant.length ? relevant : clients;
  const context = { company: clean.company || {}, schema: clean.schema || {}, clients: selected, tables: clean.tables || [] };
  let serialized = JSON.stringify(context);
  if (serialized.length > MAX_CONTEXT_CHARS) {
    context.tables = [];
    context.clients = selected.map(client => ({
      id: client.id, name: client.name, credit: client.credit, phones: client.phones,
      calls: client.calls, contracts: (client.contracts || []).map(contract => ({
        id: contract.id, items: contract.items, sub: contract.sub, type: contract.type,
        months: contract.months, total: contract.total, down: contract.down,
        discount: contract.discount, cost: contract.cost, date: contract.date,
        note: contract.note, payments: contract.payments
      }))
    }));
    serialized = JSON.stringify(context);
  }
  return { context, serialized, matchedCount: relevant.length };
}

async function geminiGenerate({ apiKey, model = DEFAULT_MODEL, system, prompt, schema, history = [] }) {
  if (!apiKey) {
    const error = new Error('GEMINI_API_KEY is not configured');
    error.code = 'AI_NOT_CONFIGURED';
    throw error;
  }
  const endpoint = `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(model)}:generateContent?key=${encodeURIComponent(apiKey)}`;
  const payload = {
    systemInstruction: { parts: [{ text: system }] },
    contents: [...history, { role: 'user', parts: [{ text: prompt }] }],
    generationConfig: {
      temperature: 0.1,
      maxOutputTokens: 4096,
      responseMimeType: 'application/json',
      responseSchema: schema
    }
  };
  const response = await fetch(endpoint, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(payload),
    signal: AbortSignal.timeout(30000)
  });
  const raw = await response.text();
  let body;
  try { body = JSON.parse(raw); } catch { body = {}; }
  if (!response.ok) {
    const error = new Error(body?.error?.message || `Gemini HTTP ${response.status}`);
    error.status = response.status;
    error.code = 'AI_PROVIDER_ERROR';
    throw error;
  }
  const text = body?.candidates?.[0]?.content?.parts?.map(part => part.text || '').join('') || '';
  if (!text) throw Object.assign(new Error('Gemini returned an empty response'), { code: 'AI_EMPTY_RESPONSE' });
  try { return JSON.parse(text); } catch { throw Object.assign(new Error('Gemini returned invalid JSON'), { code: 'AI_INVALID_JSON' }); }
}

const answerSchema = {
  type: 'OBJECT',
  properties: {
    answer: { type: 'STRING', description: 'إجابة عربية فصحى مهنية، مبنية فقط على السجلات المرسلة.' },
    facts: { type: 'ARRAY', items: { type: 'STRING' }, description: 'حقائق مستخرجة حرفيًا أو حسابيًا من البيانات.' },
    missing: { type: 'ARRAY', items: { type: 'STRING' }, description: 'بيانات مطلوبة لكنها غير موجودة.' },
    sources: { type: 'ARRAY', items: { type: 'STRING' }, description: 'معرّفات العملاء أو العقود المستخدمة.' }
  },
  required: ['answer', 'facts', 'missing', 'sources']
};

const proposalSchema = {
  type: 'OBJECT',
  properties: {
    kind: { type: 'STRING', enum: ['none', 'add_client', 'update_client', 'add_contract', 'add_payment'] },
    explanation: { type: 'STRING' },
    missing: { type: 'ARRAY', items: { type: 'STRING' } },
    clientId: { type: 'INTEGER' },
    fields: { type: 'OBJECT', properties: {
      name: { type: 'STRING' }, credit: { type: 'NUMBER' }, phones: { type: 'ARRAY', items: { type: 'OBJECT', properties: { n: { type: 'STRING' }, l: { type: 'STRING' } }, required: ['n', 'l'] } },
      contractId: { type: 'INTEGER' }, amount: { type: 'NUMBER' }, method: { type: 'STRING' }, ref: { type: 'STRING' }, items: { type: 'STRING' }, sub: { type: 'STRING' }, type: { type: 'STRING' }, months: { type: 'NUMBER' }, total: { type: 'NUMBER' }, down: { type: 'NUMBER' }, discount: { type: 'NUMBER' }, cost: { type: 'NUMBER' }, date: { type: 'STRING' }, note: { type: 'STRING' }
    } },
    confirmationText: { type: 'STRING' }
  },
  required: ['kind', 'explanation', 'missing', 'fields', 'confirmationText']
};

function sign(value, secret) {
  return crypto.createHmac('sha256', secret).update(value).digest('base64url');
}

function makeToken(proposal, baseRev, secret) {
  const payload = Buffer.from(JSON.stringify({ proposal, baseRev, exp: Date.now() + PROPOSAL_TTL_MS, nonce: crypto.randomUUID() })).toString('base64url');
  return `${payload}.${sign(payload, secret)}`;
}

function readToken(token, secret) {
  const [payload, signature] = String(token || '').split('.');
  const expected = payload ? sign(payload, secret) : '';
  const actualBytes = Buffer.from(String(signature || ''));
  const expectedBytes = Buffer.from(expected);
  if (!payload || !signature || actualBytes.length !== expectedBytes.length || !crypto.timingSafeEqual(actualBytes, expectedBytes)) throw Object.assign(new Error('invalid proposal token'), { code: 'INVALID_PROPOSAL_TOKEN' });
  const parsed = JSON.parse(Buffer.from(payload, 'base64url').toString('utf8'));
  if (!parsed.exp || parsed.exp < Date.now()) throw Object.assign(new Error('proposal expired'), { code: 'EXPIRED_PROPOSAL' });
  return parsed;
}

function validateProposal(proposal, document) {
  const p = proposal && typeof proposal === 'object' ? proposal : {};
  const fields = p.fields && typeof p.fields === 'object' ? p.fields : {};
  const missing = Array.isArray(p.missing) ? p.missing.filter(Boolean).map(String) : [];
  const clients = Array.isArray(document?.clients) ? document.clients : [];
  const result = { kind: p.kind || 'none', explanation: String(p.explanation || ''), missing, clientId: p.clientId == null ? null : Number(p.clientId), fields: {}, confirmationText: String(p.confirmationText || '') };
  if (!['none', 'add_client', 'update_client', 'add_contract', 'add_payment'].includes(result.kind)) throw Object.assign(new Error('unsupported proposal kind'), { code: 'INVALID_PROPOSAL' });
  if (result.kind === 'none') return result;
  if (missing.length) return result;
  if (result.kind === 'add_client') {
    result.fields = { name: String(fields.name || '').trim(), credit: finite(fields.credit, 0), phones: Array.isArray(fields.phones) ? fields.phones.map(p => ({ n: String(p?.n || '').trim(), l: String(p?.l || '').trim() })) : [] };
    if (!result.fields.name) result.missing.push('اسم العميل');
    if (fields.credit === undefined || fields.credit === null || fields.credit === '') result.missing.push('الرصيد الافتتاحي للعميل');
    if (clients.some(c => normalize(c.name) === normalize(result.fields.name))) result.missing.push('العميل موجود مسبقًا؛ يلزم تحديد عميل مختلف');
  } else if (result.kind === 'update_client') {
    const client = clients.find(c => Number(c.id) === result.clientId);
    if (!client) result.missing.push('معرّف العميل الصحيح');
    const allowed = ['name', 'credit', 'phones'];
    result.fields = Object.fromEntries(allowed.filter(key => fields[key] !== undefined).map(key => [key, key === 'name' ? String(fields[key]).trim() : key === 'phones' ? (Array.isArray(fields[key]) ? fields[key].map(p => ({ n: String(p?.n || '').trim(), l: String(p?.l || '').trim() })) : []) : finite(fields[key], NaN)]));
    if (!Object.keys(result.fields).length) result.missing.push('حقل واحد على الأقل للتعديل');
    if (result.fields.name === '') result.missing.push('اسم العميل غير فارغ');
    if (Object.values(result.fields).some(value => typeof value === 'number' && !Number.isFinite(value))) result.missing.push('قيمة مالية صحيحة');
  } else if (result.kind === 'add_contract') {
    if (!clients.some(c => Number(c.id) === result.clientId)) result.missing.push('معرّف العميل الصحيح');
    const numeric = ['months', 'total', 'down', 'discount', 'cost'];
    result.fields = { items: String(fields.items || ''), sub: String(fields.sub || ''), type: String(fields.type || ''), date: String(fields.date || ''), note: String(fields.note || '') };
    for (const key of numeric) result.fields[key] = finite(fields[key], NaN);
    if (!result.fields.items) result.missing.push('وصف العقد أو المواد');
    for (const key of numeric) if (!Number.isFinite(result.fields[key]) || result.fields[key] < 0) result.missing.push(`قيمة صحيحة للحقل ${key}`);
  } else if (result.kind === 'add_payment') {
    const contractId = Number(fields.contractId);
    result.fields = { contractId, amount: finite(fields.amount, NaN), date: String(fields.date || ''), method: String(fields.method || ''), ref: String(fields.ref || ''), note: String(fields.note || '') };
    const contract = clients.flatMap(c => c.contracts || []).find(k => Number(k.id) === contractId);
    if (!contract) result.missing.push('معرّف العقد الصحيح');
    if (!Number.isFinite(result.fields.amount) || result.fields.amount <= 0) result.missing.push('مبلغ دفعة صحيح أكبر من صفر');
    if (!result.fields.date) result.missing.push('تاريخ الدفع الموجود في الطلب');
    if (!result.fields.method) result.missing.push('طريقة الدفع');
  }
  return result;
}

function applyProposal(document, proposal) {
  const next = JSON.parse(JSON.stringify(document));
  const clients = next.clients || (next.clients = []);
  if (proposal.kind === 'add_client') {
    const id = clients.reduce((max, client) => Math.max(max, finite(client.id, 0)), 0) + 1;
    clients.push({ id, name: proposal.fields.name, credit: proposal.fields.credit, x: {}, phones: proposal.fields.phones, calls: [], contracts: [] });
  } else if (proposal.kind === 'update_client') {
    const client = clients.find(c => Number(c.id) === proposal.clientId);
    Object.assign(client, proposal.fields);
  } else if (proposal.kind === 'add_contract') {
    const client = clients.find(c => Number(c.id) === proposal.clientId);
    const id = clients.flatMap(c => c.contracts || []).reduce((max, contract) => Math.max(max, finite(contract.id, 0)), 0) + 1;
    client.contracts = client.contracts || [];
    client.contracts.push({ id, ...proposal.fields, payments: [], x: {} });
  } else if (proposal.kind === 'add_payment') {
    const contract = clients.flatMap(c => c.contracts || []).find(k => Number(k.id) === Number(proposal.fields.contractId));
    contract.payments = contract.payments || [];
    const id = contract.payments.reduce((max, payment) => Math.max(max, finite(payment.id, 0)), 0) + 1;
    contract.payments.push({ id, amount: proposal.fields.amount, date: proposal.fields.date, method: proposal.fields.method, ref: proposal.fields.ref, note: proposal.fields.note, x: {} });
  }
  next.audit = [{ t: new Date().toISOString().slice(0, 10), a: 'AI: ' + proposal.kind, k: proposal.clientId || undefined }, ...(next.audit || [])].slice(0, 500);
  return next;
}

function roleError() { return Object.assign(new Error('user role is not allowed for this operation'), { code: 'ROLE_FORBIDDEN' }); }

function checkRole(proposal, role) {
  const userRole = ['viewer', 'staff', 'admin'].includes(role) ? role : 'viewer';
  if (userRole === 'viewer' || proposal.kind === 'none') throw roleError();
  if (userRole === 'staff' && !['add_client', 'update_client', 'add_payment'].includes(proposal.kind)) throw roleError();
  if (userRole === 'staff' && proposal.kind === 'update_client' && Object.keys(proposal.fields).some(key => !['name', 'phones'].includes(key))) throw roleError();
  if (proposal.kind === 'add_payment' && userRole !== 'admin') {
    const paymentDate = Date.parse(`${proposal.fields.date}T00:00:00Z`);
    if (Number.isFinite(paymentDate) && Date.now() - paymentDate > 24 * 3600 * 1000) throw roleError();
  }
  return userRole;
}

function operationView(proposal) {
  const map = { add_client: ['INSERT', 'clients', null], update_client: ['UPDATE', 'clients', proposal.clientId], add_contract: ['INSERT', 'contracts', null], add_payment: ['INSERT', 'payments', null] };
  const [operation, collection, recordId] = map[proposal.kind] || [null, null, null];
  return { operation, collection, record_id: recordId, data: proposal.kind === 'update_client' ? { clientId: proposal.clientId, ...proposal.fields } : proposal.fields };
}

function createAssistant({ readAll, writeAll, currentRev, apiKey = process.env.GEMINI_API_KEY, model = DEFAULT_MODEL, secret = process.env.PESS_AI_SECRET || process.env.PESS_TOKEN || crypto.randomBytes(32).toString('hex') }) {
  const sessions = new Map();
  const dateToday = () => new Date().toISOString().slice(0, 10);
  const decorate = proposal => ({ ...proposal, ...operationView(proposal) });
  const answer = async (question, options = {}) => {
    const q = String(question || '').trim();
    if (!q) throw Object.assign(new Error('message is required'), { code: 'INVALID_INPUT' });
    const { serialized, matchedCount } = makeContext(readAll(), q);
    const role = options.role || 'viewer';
    const date = options.today || dateToday();
    return { ...(await geminiGenerate({ apiKey, model,
      system: `أنت مساعد PESS العربي التفاعلي. التاريخ الفعلي اليوم هو ${date}. صلاحية المستخدم الحالية هي ${role}. أجب بالفصحى وبأسلوب مهني. استخدم DATA فقط؛ لا تخمّن أي رقم أو تاريخ أو اسم. إذا لم توجد المعلومة فاذكر أنها غير مسجلة وضعها في missing. لا تنفذ أي تعديل من خلال عملية القراءة. لا تعرض بيانات خارج صلاحية المستخدم.`,
      prompt: `QUESTION:\n${q}\n\nDATA (authoritative JSON; no other source is allowed):\n${serialized}`,
      schema: answerSchema, history: options.history || [] })), matchedCount, today: date, userRole: role };
  };
  return {
    async answer(question, options) { return answer(question, options); },
    async chat(sessionId, question, role = 'viewer') {
      const id = String(sessionId || crypto.randomUUID());
      const history = sessions.get(id) || [];
      const result = await answer(question, { role, history });
      const next = [...history, { role: 'user', parts: [{ text: String(question) }] }, { role: 'model', parts: [{ text: JSON.stringify(result) }] }].slice(-20);
      sessions.set(id, next);
      return { sessionId: id, ...result };
    },
    clearSession(sessionId) { sessions.delete(String(sessionId || '')); },
    async propose(instruction, options = {}) {
      const q = String(instruction || '').trim();
      if (!q) throw Object.assign(new Error('instruction is required'), { code: 'INVALID_INPUT' });
      const role = options.role || 'viewer';
      if (role === 'viewer') throw roleError();
      const baseRev = currentRev();
      const { serialized } = makeContext(readAll(), q);
      const raw = await geminiGenerate({ apiKey, model,
        system: `أنت محلل عمليات لنظام PESS. التاريخ الفعلي اليوم هو ${dateToday()}. صلاحية المستخدم هي ${role}. حوّل الطلب إلى مقترح واحد فقط: none أو add_client أو update_client أو add_contract أو add_payment. لا تخترع قيمة ناقصة. لا تولّد حذفًا نهائيًا. الموظف staff لا يضيف عقودًا ولا يعدل مبالغ أو دفعات قديمة.`,
        prompt: `REQUEST:\n${q}\n\nCURRENT DATA (authoritative JSON):\n${serialized}`,
        schema: proposalSchema });
      const proposal = validateProposal(raw, readAll());
      if (proposal.kind !== 'none' && !proposal.missing.length) checkRole(proposal, role);
      const decorated = decorate(proposal);
      if (proposal.kind === 'none' || proposal.missing.length) return { proposal: decorated, baseRev, confirmationToken: null };
      return { proposal: decorated, baseRev, confirmationToken: makeToken({ ...proposal, role }, baseRev, secret) };
    },
    commit(token, confirm, role = 'viewer') {
      if (confirm !== true) throw Object.assign(new Error('explicit confirmation is required'), { code: 'CONFIRMATION_REQUIRED' });
      const parsed = readToken(token, secret);
      if (parsed.baseRev !== currentRev()) throw Object.assign(new Error('data changed; create a new proposal'), { code: 'STALE_PROPOSAL' });
      const proposal = validateProposal(parsed.proposal, readAll());
      if (proposal.kind === 'none' || proposal.missing.length) throw Object.assign(new Error('proposal is no longer valid'), { code: 'INVALID_PROPOSAL' });
      checkRole(proposal, role);
      return { rev: writeAll(applyProposal(readAll(), proposal)), proposal: decorate(proposal) };
    }
  };
}

module.exports = { createAssistant, makeContext, validateProposal };
