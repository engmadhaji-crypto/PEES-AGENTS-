'use strict';
// PESS V27 server — يتطلب Node.js 22.12 أو أحدث.
const http = require('http'), fs = require('fs'), path = require('path');
const { DatabaseSync } = require('node:sqlite');
const { createAssistant } = require('./ai-assistant');
const PORT = +process.env.PORT || 3000, TOKEN = process.env.PESS_TOKEN || '';
const DBF = process.env.PESS_DB || path.join(__dirname, 'data', 'pess.db');
const ORIGINS = new Set((process.env.PESS_ORIGINS || '').split(',').map(x => x.trim()).filter(Boolean));
if (process.env.NODE_ENV === 'production' && !TOKEN) throw new Error('PESS_TOKEN is required in production');
fs.mkdirSync(path.dirname(DBF), { recursive: true });
const db = new DatabaseSync(DBF);
db.exec('PRAGMA journal_mode=WAL; PRAGMA foreign_keys=ON;');
try { db.exec("ALTER TABLE contracts ADD COLUMN sub TEXT NOT NULL DEFAULT ''"); } catch (e) { /* موجود */ }
db.exec(fs.readFileSync(path.join(__dirname, 'schema.sql'), 'utf8'));
const J = s => { try { return JSON.parse(s) } catch (e) { return {} } };
const USER_ROLES = J(process.env.PESS_USER_ROLES || '{}');
const roleFor = req => {
  const token = String(req.headers['x-token'] || '');
  const configured = USER_ROLES[token] || process.env.PESS_DEFAULT_ROLE;
  if (configured) return ['viewer', 'staff', 'admin'].includes(configured) ? configured : 'viewer';
  if (process.env.NODE_ENV !== 'production' && ['viewer', 'staff', 'admin'].includes(req.headers['x-user-role'])) return req.headers['x-user-role'];
  return 'viewer';
};
const getMeta = k => { const r = db.prepare('SELECT v FROM meta WHERE k=?').get(k); return r ? r.v : null };
const setMeta = (k, v) => db.prepare('INSERT INTO meta(k,v) VALUES(?,?) ON CONFLICT(k) DO UPDATE SET v=excluded.v').run(k, String(v));
const rev = () => +getMeta('rev') || 0;
function readAll() {
  const clients = db.prepare('SELECT * FROM clients ORDER BY id').all().map(c => ({ id: c.id, name: c.name, credit: c.credit, x: J(c.x), phones: [], calls: [], contracts: [] }));
  const by = new Map(clients.map(c => [c.id, c]));
  for (const p of db.prepare('SELECT * FROM phones ORDER BY id').all()) by.get(p.client_id)?.phones.push({ n: p.number, l: p.label });
  for (const k of db.prepare('SELECT * FROM calls ORDER BY id').all()) by.get(k.client_id)?.calls.push({ date: k.at, type: k.type, result: k.result, note: k.note });
  const cm = new Map();
  for (const k of db.prepare('SELECT * FROM contracts ORDER BY id').all()) { const o = { id: k.id, items: k.items, sub: k.sub || '', type: k.type, months: k.months, total: k.total, down: k.down, discount: k.discount, cost: k.cost, date: k.date, note: k.note, x: J(k.x), payments: [] }; cm.set(k.id, o); by.get(k.client_id)?.contracts.push(o); }
  for (const p of db.prepare('SELECT * FROM payments ORDER BY contract_id, seq').all()) cm.get(p.contract_id)?.payments.push({ id: p.seq, amount: p.amount, date: p.date, method: p.method, ref: p.ref, note: p.note, x: J(p.x) });
  const tables = db.prepare('SELECT * FROM custom_tables ORDER BY rowid').all().map(t => ({ id: t.id, name: t.name, rows: [] })); const tm = new Map(tables.map(t => [t.id, t]));
  for (const r of db.prepare('SELECT * FROM custom_rows ORDER BY table_id, rid').all()) tm.get(r.table_id)?.rows.push({ id: r.rid, x: J(r.x) });
  const audit = db.prepare('SELECT * FROM audit ORDER BY id DESC LIMIT 500').all().map(a => ({ t: a.at, a: a.action, k: a.k || undefined }));
  return { ...J(getMeta('doc')), clients, tables, audit };
}
function writeAll(d) {
  if (!d || !Array.isArray(d.clients)) throw new Error('bad data');
  const n = v => Number.isFinite(+v) ? +v : 0, s = v => v == null ? '' : String(v), j = v => JSON.stringify(v || {});
  db.exec('BEGIN IMMEDIATE');
  try {
    for (const t of ['payments', 'contracts', 'phones', 'calls', 'clients', 'custom_rows', 'custom_tables', 'audit']) db.exec('DELETE FROM ' + t);
    const ic = db.prepare('INSERT INTO clients(id,name,credit,x) VALUES(?,?,?,?)'), ip = db.prepare('INSERT INTO phones(client_id,number,label) VALUES(?,?,?)'), icl = db.prepare('INSERT INTO calls(client_id,at,type,result,note) VALUES(?,?,?,?,?)'), ik = db.prepare('INSERT INTO contracts(id,client_id,items,sub,type,months,total,down,discount,cost,date,note,x) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)'), ipy = db.prepare('INSERT INTO payments(contract_id,seq,amount,date,method,ref,note,x) VALUES(?,?,?,?,?,?,?,?)');
    for (const c of d.clients) { ic.run(n(c.id), s(c.name), n(c.credit), j(c.x)); for (const p of c.phones || []) ip.run(n(c.id), s(p.n), s(p.l)); for (const k of c.calls || []) icl.run(n(c.id), s(k.date), s(k.type), s(k.result), s(k.note)); for (const k of c.contracts || []) { ik.run(n(k.id), n(c.id), s(k.items), s(k.sub), s(k.type), n(k.months), n(k.total), n(k.down), n(k.discount), n(k.cost), s(k.date), s(k.note), j(k.x)); (k.payments || []).forEach((p, i) => ipy.run(n(k.id), i + 1, n(p.amount), s(p.date), s(p.method), s(p.ref), s(p.note), j(p.x))); } }
    const it = db.prepare('INSERT INTO custom_tables(id,name) VALUES(?,?)'), ir = db.prepare('INSERT INTO custom_rows(table_id,rid,x) VALUES(?,?,?)'); for (const t of d.tables || []) { it.run(s(t.id), s(t.name)); for (const r of t.rows || []) ir.run(s(t.id), n(r.id), j(r.x)); }
    const ia = db.prepare('INSERT INTO audit(at,action,k) VALUES(?,?,?)'); for (const a of [...(d.audit || [])].slice(0, 500).reverse()) ia.run(s(a.t), s(a.a), a.k == null ? null : s(a.k));
    setMeta('doc', JSON.stringify({ company: d.company || {}, schema: d.schema || {}, lists: d.lists || null, m1: d.m1 || 0 })); const r = rev() + 1; setMeta('rev', r); db.exec('COMMIT'); return r;
  } catch (e) { db.exec('ROLLBACK'); throw e; }
}
const aiAssistant = createAssistant({ readAll, writeAll, currentRev: rev });
const body = req => new Promise((ok, no) => { let b = '', n = 0; req.on('data', c => { n += c.length; if (n > 30e6) { no(new Error('too large')); req.destroy() } else b += c }); req.on('end', () => ok(b)); req.on('error', no) });
const staticFiles = { '/manifest.json': ['manifest.json', 'application/manifest+json; charset=utf-8'], '/sw.js': ['sw.js', 'application/javascript; charset=utf-8'], '/ai-assistant.html': ['ai-assistant.html', 'text/html; charset=utf-8'] };
const srv = http.createServer(async (req, res) => {
  const u = new URL(req.url, 'http://x'); const origin = req.headers.origin;
  const allowOrigin = origin && (ORIGINS.has(origin) || ORIGINS.has('*')) ? origin : (ORIGINS.has('*') ? '*' : undefined);
  const headers = { 'Cache-Control': 'no-store', 'X-Content-Type-Options': 'nosniff', 'X-Frame-Options': 'SAMEORIGIN', 'Referrer-Policy': 'no-referrer', ...(allowOrigin ? { 'Access-Control-Allow-Origin': allowOrigin, 'Access-Control-Allow-Headers': 'Content-Type, x-token, x-ai-session, x-user-role', 'Access-Control-Allow-Methods': 'GET, PUT, POST, OPTIONS', 'Vary': 'Origin' } : {}) };
  const send = (c, o, t = 'application/json; charset=utf-8') => { res.writeHead(c, { 'Content-Type': t, ...headers }); res.end(typeof o === 'string' ? o : JSON.stringify(o)) };
  try {
    if (req.method === 'OPTIONS') return send(204, '');
    if (u.pathname === '/' || u.pathname === '/index.html') { const ui = [path.join(__dirname, 'public', 'index.html'), path.join(__dirname, 'index.html')].find(f => fs.existsSync(f)); if (!ui) return send(404, { error: 'index.html not found' }); return send(200, fs.readFileSync(ui, 'utf8'), 'text/html; charset=utf-8'); }
    if (staticFiles[u.pathname]) { const [f, t] = staticFiles[u.pathname]; return send(200, fs.readFileSync(path.join(__dirname, f), 'utf8'), t); }
    if (u.pathname === '/api/health') return send(200, { pess: 1, rev: rev(), auth: !!TOKEN, production: process.env.NODE_ENV === 'production' });
    if (u.pathname.startsWith('/api/')) {
      if (TOKEN && req.headers['x-token'] !== TOKEN) return send(401, { error: 'unauthorized' });
      if (u.pathname === '/api/data' && req.method === 'GET') return send(200, { rev: rev(), data: readAll() });
      if (u.pathname === '/api/data' && req.method === 'PUT') { const b = JSON.parse(await body(req)); if (b.baseRev !== -1 && b.baseRev !== rev()) return send(409, { error: 'conflict', rev: rev() }); return send(200, { rev: writeAll(b.data) }); }
      const userRole = roleFor(req);
      if (u.pathname === '/api/ai/status' && req.method === 'GET') return send(200, { ok: true, configured: !!process.env.GEMINI_API_KEY, model: process.env.GEMINI_MODEL || 'gemini-2.5-flash', role: userRole });
      if (u.pathname === '/api/ai/query' && req.method === 'POST') { const b = JSON.parse(await body(req)); return send(200, await aiAssistant.answer(b.message, { role: userRole, today: new Date().toISOString().slice(0, 10) })); }
      if (u.pathname === '/api/ai/chat' && req.method === 'POST') { const b = JSON.parse(await body(req)); return send(200, await aiAssistant.chat(b.sessionId || req.headers['x-ai-session'], b.message, userRole)); }
      if (u.pathname === '/api/ai/session/clear' && req.method === 'POST') { const b = JSON.parse(await body(req)); aiAssistant.clearSession(b.sessionId || req.headers['x-ai-session']); return send(200, { ok: true }); }
      if (u.pathname === '/api/ai/quick' && req.method === 'POST') {
        const b = JSON.parse(await body(req));
        const prompts = {
          schedule_installments: 'أريد جدولة أقساط لعميل. لا تنشئ أو تعدل أي سجل؛ اعرض فقط أن المستخدم سيختار العميل والعقد من نافذة التطبيق، ثم اشرح جدول الأقساط اعتمادًا على إجمالي العقد ومدة التقسيط وتاريخ العقد المسجلين فقط. إذا نقص أي حقل فاذكره.',
          record_payment: 'أريد تسجيل دفعة جديدة. لا تحفظ أي شيء؛ اعرض فقط أن المستخدم سيختار العميل والعقد من نافذة التطبيق، واذكر الحقول المطلوبة للتسجيل دون اختراع مبلغ أو تاريخ.',
          contract_overpayments: 'افحص جميع العقود، واحسب مجموع دفعات كل عقد، وقارنه بقيمة العقد الأساسية المسجلة. اعرض فقط العقود التي تجاوز مجموع دفعاتها قيمة العقد، مع العميل ورقم العقد والقيمة والدفعات والفرق، ولا تخترع بيانات.',
          profit_discounts: 'أعطني تقريرًا مفصلًا بجميع الأرباح الإضافية والخصومات المسجلة في النظام. احسب من القيم المسجلة فقط، وافصل الخصم عن الربح، واذكر العملاء والعقود والقيم والإجماليات.',
          overdue_balances: 'من هم العملاء المتأخرون عن السداد؟ ومن هم أصحاب أعلى مبالغ متبقية؟ استخدم حالة العقود والمتبقي المحسوب من البيانات المسجلة فقط، واعرض ترتيبًا واضحًا دون اختراع تواريخ.',
          top_10_profit: 'اعرض جدولًا بأعلى 10 عملاء تحقيقًا للأرباح في النظام مرتبًا من الأعلى إلى الأقل. احسب الربح من إجمالي العقد ناقص التكلفة والخصم وفق البيانات المسجلة فقط، واذكر العملاء والقيم والعقود المستخدمة.'
        };
        if (!prompts[b.command]) return send(400, { error: 'unknown_quick_command' });
        const result = await aiAssistant.chat(b.sessionId || req.headers['x-ai-session'], prompts[b.command], userRole);
        return send(200, { ...result, quickAction: b.command === 'schedule_installments' ? 'open_schedule' : b.command === 'record_payment' ? 'open_payment' : null });
      }
      if (u.pathname === '/api/ai/proposal' && req.method === 'POST') { const b = JSON.parse(await body(req)); return send(200, await aiAssistant.propose(b.instruction, { role: userRole })); }
      if (u.pathname === '/api/ai/commit' && req.method === 'POST') { const b = JSON.parse(await body(req)); return send(200, aiAssistant.commit(b.confirmationToken, b.confirm === true, userRole)); }
      if (u.pathname === '/api/sql' && req.method === 'POST') { const { sql } = JSON.parse(await body(req)); const query = String(sql || '').trim(); if (!/^select\b/i.test(query) || /;|\b(insert|update|delete|drop|alter|pragma|attach|detach|vacuum|replace)\b/i.test(query)) return send(400, { error: 'read_only_select_required' }); const ro = new DatabaseSync(DBF, { readOnly: true }); try { return send(200, { rows: ro.prepare(query).all().slice(0, 5000) }) } finally { ro.close() } }
    }
    send(404, { error: 'not found' });
  } catch (e) {
    const code = e && e.code;
    const status = code === 'AI_NOT_CONFIGURED' ? 503 : code === 'STALE_PROPOSAL' ? 409 : code === 'ROLE_FORBIDDEN' ? 403 : code === 'INVALID_INPUT' || code === 'INVALID_PROPOSAL' || code === 'INVALID_PROPOSAL_TOKEN' || code === 'EXPIRED_PROPOSAL' || code === 'CONFIRMATION_REQUIRED' ? 400 : code === 'AI_PROVIDER_ERROR' || code === 'AI_EMPTY_RESPONSE' || code === 'AI_INVALID_JSON' ? 502 : 500;
    send(status, { error: code || 'server_error', message: String(e.message || e) });
  }
});
function backup() { try { const dir = path.join(path.dirname(DBF), 'backups'); fs.mkdirSync(dir, { recursive: true }); const f = path.join(dir, 'pess-' + new Date().toISOString().slice(0, 16).replace(/[-:T]/g, '') + '.db'); if (!fs.existsSync(f)) db.exec("VACUUM INTO '" + f.replace(/'/g, "''") + "'"); fs.readdirSync(dir).sort().slice(0, -20).forEach(x => fs.unlinkSync(path.join(dir, x))); } catch (e) { console.error('backup failed:', e.message); } }
backup(); setInterval(backup, 6 * 3600e3).unref();
srv.listen(PORT, '0.0.0.0', () => console.log('PESS server on :' + PORT + (TOKEN ? ' (token required)' : ' (NO TOKEN — set PESS_TOKEN before exposing online)') + '\nDB: ' + DBF));
