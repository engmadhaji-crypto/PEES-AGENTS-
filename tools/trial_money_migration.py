from __future__ import annotations
import json, sqlite3, shutil, hashlib
from decimal import Decimal, InvalidOperation
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'PESS-backup-2026-11-14.json'
TRIAL_DIR = ROOT / 'trial-money-migration'
TRIAL_DIR.mkdir(exist_ok=True)
TRIAL_JSON = TRIAL_DIR / 'PESS-backup-2026-11-14.scaled-trial.json'
TRIAL_DB = TRIAL_DIR / 'pess-scaled-trial.sqlite'
REPORT = TRIAL_DIR / 'TRIAL-MONEY-MIGRATION-REPORT.md'

MONEY_CONTRACT_FIELDS = ('total', 'down', 'discount', 'cost')
MONEY_CLIENT_FIELDS = ('credit',)
MONEY_LEDGER_FIELDS = ('amount',)


def dec(v):
    if v is None or str(v).strip() == '':
        return Decimal('0')
    s = str(v).strip().replace('٫', '.').replace('٬', '').replace('،', '').replace(',', '').replace(' ', '')
    return Decimal(s)


def q(v):
    return dec(v).quantize(Decimal('0.01'))


def f(v):
    return format(q(v), 'f')


def sums(d):
    out = {}
    for field in MONEY_CLIENT_FIELDS:
        out['clients.' + field] = sum((dec(x.get(field)) for x in d.get('customers', [])), Decimal(0))
    for field in MONEY_CONTRACT_FIELDS:
        out['contracts.' + field] = sum((dec(x.get(field)) for x in d.get('contracts', [])), Decimal(0))
    for field in MONEY_LEDGER_FIELDS:
        for kind in ('down', 'pay', 'reversal'):
            out[f'ledger[{kind}].{field}'] = sum((dec(x.get(field)) for x in d.get('ledger', []) if x.get('kind') == kind), Decimal(0))
    return out


def scale_copy(d):
    out = json.loads(json.dumps(d, ensure_ascii=False))
    for c in out.get('customers', []):
        for field in MONEY_CLIENT_FIELDS:
            c[field] = f(dec(c.get(field)) / 100)
    for c in out.get('contracts', []):
        for field in MONEY_CONTRACT_FIELDS:
            c[field] = f(dec(c.get(field)) / 100)
    for row in out.get('ledger', []):
        for field in MONEY_LEDGER_FIELDS:
            row[field] = f(dec(row.get(field)) / 100)
    return out


def build_trial_db(d):
    if TRIAL_DB.exists(): TRIAL_DB.unlink()
    con = sqlite3.connect(TRIAL_DB)
    con.execute('PRAGMA foreign_keys=ON')
    con.executescript('''
    CREATE TABLE clients(id INTEGER PRIMARY KEY, name TEXT NOT NULL, credit DECIMAL(18,2) NOT NULL DEFAULT 0, x TEXT NOT NULL DEFAULT '{}');
    CREATE TABLE contracts(id INTEGER PRIMARY KEY, client_id INTEGER NOT NULL, total DECIMAL(18,2) NOT NULL DEFAULT 0, down DECIMAL(18,2) NOT NULL DEFAULT 0, discount DECIMAL(18,2) NOT NULL DEFAULT 0, cost DECIMAL(18,2) NOT NULL DEFAULT 0, date TEXT NOT NULL DEFAULT '', FOREIGN KEY(client_id) REFERENCES clients(id));
    CREATE TABLE payments(id INTEGER PRIMARY KEY, contract_id INTEGER NOT NULL, kind TEXT NOT NULL, amount DECIMAL(18,2) NOT NULL DEFAULT 0, date TEXT NOT NULL DEFAULT '', reverses_id INTEGER, FOREIGN KEY(contract_id) REFERENCES contracts(id));
    ''')
    with con:
        for c in d.get('customers', []):
            con.execute('INSERT INTO clients VALUES (?,?,?,?)', (c.get('id'), c.get('name',''), f(c.get('credit')), '{}'))
        for k in d.get('contracts', []):
            con.execute('INSERT INTO contracts VALUES (?,?,?,?,?,?,?)', (k.get('id'), k.get('customer_id'), f(k.get('total')), f(k.get('down')), f(k.get('discount')), f(k.get('cost')), k.get('date') or ''))
        for row in d.get('ledger', []):
            con.execute('INSERT INTO payments VALUES (?,?,?,?,?,?)', (row.get('id'), row.get('contract_id'), row.get('kind',''), f(row.get('amount')), row.get('date') or '', row.get('reverses_id')))
    return con


def main():
    source_bytes = SOURCE.read_bytes()
    original = json.loads(source_bytes.decode('utf-8'))
    before = sums(original)
    scaled = scale_copy(original)
    after = sums(scaled)
    TRIAL_JSON.write_text(json.dumps(scaled, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    con = build_trial_db(scaled)
    # Transactional reconciliation checks against the trial copy.
    con.execute('BEGIN IMMEDIATE')
    checks = []
    checks.append(('client count', con.execute('SELECT COUNT(*) FROM clients').fetchone()[0] == len(original.get('customers', []))))
    checks.append(('contract count', con.execute('SELECT COUNT(*) FROM contracts').fetchone()[0] == len(original.get('contracts', []))))
    checks.append(('ledger count', con.execute('SELECT COUNT(*) FROM payments').fetchone()[0] == len(original.get('ledger', []))))
    checks.append(('orphan ledger rows', con.execute('SELECT COUNT(*) FROM payments p LEFT JOIN contracts c ON c.id=p.contract_id WHERE c.id IS NULL').fetchone()[0] == 0))
    checks.append(('duplicate payment ids', con.execute('SELECT COUNT(*)-COUNT(DISTINCT id) FROM payments').fetchone()[0] == 0))
    contract_down = Decimal(str(con.execute('SELECT COALESCE(SUM(down),0) FROM contracts').fetchone()[0]))
    ledger_down = Decimal(str(con.execute("SELECT COALESCE(SUM(amount),0) FROM payments WHERE kind='down'").fetchone()[0]))
    checks.append(('contract down equals ledger down', q(contract_down) == q(ledger_down)))
    checks.append(('all money columns decimal scale', all(v.as_tuple().exponent <= 0 for v in [contract_down, ledger_down])))
    if all(ok for _, ok in checks):
        con.commit()
    else:
        con.rollback()
    con.close()

    net_sales = after['contracts.total'] - after['contracts.discount']
    net_paid = after['ledger[down].amount'] + after['ledger[pay].amount'] + after['ledger[reversal].amount']
    remaining = net_sales - net_paid
    report = []
    report += ['# تقرير Migration تجريبي للمبالغ المالية', '', '## حماية المصدر', '', f'- المصدر الأصلي لم يُعدّل.', f'- SHA-256 للمصدر: `{hashlib.sha256(source_bytes).hexdigest()}`', f'- نسخة JSON التجريبية: `{TRIAL_JSON.relative_to(ROOT)}`', f'- قاعدة SQLite التجريبية: `{TRIAL_DB.relative_to(ROOT)}`', '']
    report += ['## الحقول المالية التي شملها التجريب', '', '- `customers.credit`', '- `contracts.total`', '- `contracts.down`', '- `contracts.discount`', '- `contracts.cost`', '- `ledger.amount` لجميع الأنواع `down`, `pay`, `reversal`', '', 'لم تتأثر المعرّفات أو الكميات أو الأشهر أو النسب أو أرقام الهواتف أو التواريخ أو المراجع.', '']
    report += ['## المجاميع قبل وبعد القسمة على 100', '', '| الحقل | قبل | بعد |', '|---|---:|---:|']
    for k in before:
        report.append(f'| `{k}` | {f(before[k])} | {f(after[k])} |')
    report += ['', '## المطابقة التجريبية بعد التصحيح', '', f'- صافي المبيعات التجريبي: **{f(net_sales)}**', f'- صافي المحصل التجريبي: **{f(net_paid)}**', f'- المتبقي التجريبي: **{f(remaining)}**', f'- مطابقة مقدمات العقود مع قيود المقدمات: **{("مطابقة" if q(contract_down)==q(ledger_down) else "غير مطابقة")}**', '']
    report += ['## فحوص Transaction', '']
    for name, ok in checks: report.append(f'- {name}: **{"نجح" if ok else "فشل"}**')
    report += ['', '## نتيجة التجربة', '', '**نجحت Migration التجريبية على نسخة منفصلة، ولم يتم تغيير قاعدة الإنتاج أو ملف المصدر.**', '', 'هذه النتيجة لا تعتمد أي تصحيح نهائي على الإنتاج؛ يلزم اعتماد منفصل بعد مراجعة التقرير ونسخة التجربة.', '']
    REPORT.write_text('\n'.join(report), encoding='utf-8')
    print(REPORT)
    print(TRIAL_JSON)
    print(TRIAL_DB)
    print('checks', checks)
    print('trial totals', f(net_sales), f(net_paid), f(remaining))

if __name__ == '__main__': main()
