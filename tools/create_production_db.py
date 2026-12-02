from __future__ import annotations
import json, re, sqlite3, shutil, hashlib
from decimal import Decimal
from pathlib import Path

ROOT=Path(__file__).resolve().parents[1]
SOURCE=ROOT/'PESS-backup-2026-11-14.json'
DATA=ROOT/'data'
DB=DATA/'pess.db'
BACKUPS=DATA/'backups'
REPORT=ROOT/'PRODUCTION-MONEY-MIGRATION-REPORT.md'
DATA.mkdir(exist_ok=True); BACKUPS.mkdir(exist_ok=True)
source_bytes=SOURCE.read_bytes()
source=json.loads(source_bytes.decode())
if DB.exists():
    backup=BACKUPS/('pess-before-official-'+hashlib.sha256(DB.read_bytes()).hexdigest()[:16]+'.db')
    shutil.copy2(DB,backup)
else:
    backup=None

def dec(v):
    if v is None or str(v).strip()=='': return Decimal('0')
    return Decimal(str(v).strip().replace('٫','.').replace('٬','').replace('،','').replace(',','').replace(' ',''))

def money(v): return str((dec(v)/Decimal('100')).quantize(Decimal('0.01')))
def date_only(v):
    if v is None:return ''
    s=str(v).strip()
    if not s:return ''
    m=re.match(r'^(\d{4}-\d{2}-\d{2})',s)
    return m.group(1) if m else s

def j(v): return json.dumps(v or {},ensure_ascii=False,separators=(',',':'))

def normalized():
    phones={}
    for p in source.get('phones',[]): phones.setdefault(p.get('customer_id'),[]).append({'n':p.get('number',''),'l':p.get('label','')})
    ledger_by={}
    for p in source.get('ledger',[]): ledger_by.setdefault(p.get('contract_id'),[]).append(p)
    clients=[]
    for c in source.get('customers',[]):
        cs=[]
        for k in [x for x in source.get('contracts',[]) if x.get('customer_id')==c.get('id')]:
            rows=ledger_by.get(k.get('id'),[])
            downs=sum((dec(x.get('amount')) for x in rows if x.get('kind')=='down'),Decimal(0))
            payments=[{'id':x.get('id'),'amount':money(x.get('amount')),'date':date_only(x.get('date')),'method':x.get('method',''),'ref':x.get('ref',''),'note':x.get('note',''),'x':{}} for x in rows if x.get('kind') in ('pay','reversal')]
            cs.append({'id':k.get('id'),'items':k.get('items',''),'sub':k.get('sub',''),'type':k.get('type',''),'months':k.get('months',0),'total':money(k.get('total')),'down':money(downs if downs else dec(k.get('down'))),'discount':money(k.get('discount')),'cost':money(k.get('cost')),'date':date_only(k.get('date')),'note':k.get('note',''),'x':{},'payments':payments})
        clients.append({'id':c.get('id'),'name':c.get('name',''),'credit':money(c.get('credit')),'x':c.get('x') or {},'phones':phones.get(c.get('id'),[]),'calls':[],'contracts':cs})
    return {'clients':clients,'company':source.get('company',{}),'schema':{},'lists':None,'tables':[],'audit':[{'t':x.get('at',''),'a':x.get('action',''),'k':x.get('k')} for x in source.get('audit',[])][-500:]}

d=normalized()
if DB.exists(): DB.unlink()
con=sqlite3.connect(DB)
con.execute('PRAGMA foreign_keys=ON')
con.executescript((ROOT/'schema.sql').read_text())
try:
    con.execute('BEGIN IMMEDIATE')
    for c in d['clients']:
        con.execute('INSERT INTO clients(id,name,credit,x) VALUES(?,?,?,?)',(c['id'],c['name'],c['credit'],j(c['x'])))
        for p in c['phones']: con.execute('INSERT INTO phones(client_id,number,label) VALUES(?,?,?)',(c['id'],p['n'],p['l']))
        for k in c['contracts']:
            con.execute('INSERT INTO contracts(id,client_id,items,sub,type,months,total,down,discount,cost,date,note,x) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)',(k['id'],c['id'],k['items'],k['sub'],k['type'],k['months'],k['total'],k['down'],k['discount'],k['cost'],k['date'],k['note'],j(k['x'])))
            for seq,p in enumerate(k['payments'],1): con.execute('INSERT INTO payments(contract_id,seq,amount,date,method,ref,note,x) VALUES(?,?,?,?,?,?,?,?)',(k['id'],seq,p['amount'],p['date'],p['method'],p['ref'],p['note'],j(p['x'])))
    for a in d['audit']: con.execute('INSERT INTO audit(at,action,k) VALUES(?,?,?)',(a['t'],a['a'],a['k']))
    doc={'company':d['company'],'assets':source.get('assets',[]),'decisions':source.get('decisions',[]),'schema':d['schema'],'lists':d['lists'],'m1':0}
    con.execute("INSERT INTO meta(k,v) VALUES('doc',?)",(json.dumps(doc,ensure_ascii=False),))
    con.execute("INSERT INTO meta(k,v) VALUES('rev','1')")
    # integrity and accounting checks inside transaction
    checks=[]
    checks.append(('customers',con.execute('SELECT COUNT(*) FROM clients').fetchone()[0]==len(source.get('customers',[]))))
    checks.append(('contracts',con.execute('SELECT COUNT(*) FROM contracts').fetchone()[0]==len(source.get('contracts',[]))))
    checks.append(('phones',con.execute('SELECT COUNT(*) FROM phones').fetchone()[0]==len(source.get('phones',[]))))
    checks.append(('payments',con.execute('SELECT COUNT(*) FROM payments').fetchone()[0]==sum(1 for x in source.get('ledger',[]) if x.get('kind') in ('pay','reversal'))))
    checks.append(('orphan payments',con.execute('SELECT COUNT(*) FROM payments p LEFT JOIN contracts k ON k.id=p.contract_id WHERE k.id IS NULL').fetchone()[0]==0))
    checks.append(('contract down equals source ledger down', Decimal(str(con.execute('SELECT COALESCE(SUM(down),0) FROM contracts').fetchone()[0])) == (sum((dec(x.get('amount'))/100 for x in source.get('ledger',[]) if x.get('kind')=='down'),Decimal(0)))))
    if not all(ok for _,ok in checks): raise RuntimeError(checks)
    con.commit()
finally:
    con.close()

con=sqlite3.connect(DB)
summary={
 'customers':con.execute('SELECT COUNT(*) FROM clients').fetchone()[0],
 'contracts':con.execute('SELECT COUNT(*) FROM contracts').fetchone()[0],
 'phones':con.execute('SELECT COUNT(*) FROM phones').fetchone()[0],
 'payments':con.execute('SELECT COUNT(*) FROM payments').fetchone()[0],
 'total':con.execute('SELECT COALESCE(SUM(total),0) FROM contracts').fetchone()[0],
 'discount':con.execute('SELECT COALESCE(SUM(discount),0) FROM contracts').fetchone()[0],
 'down':con.execute('SELECT COALESCE(SUM(down),0) FROM contracts').fetchone()[0],
 'payments_net':con.execute('SELECT COALESCE(SUM(amount),0) FROM payments').fetchone()[0],
 'cost':con.execute('SELECT COALESCE(SUM(cost),0) FROM contracts').fetchone()[0],
}
con.close()
net_sales=Decimal(str(summary['total']))-Decimal(str(summary['discount']))
net_paid=Decimal(str(summary['down']))+Decimal(str(summary['payments_net']))
remaining=net_sales-net_paid
REPORT.write_text('\n'.join([
'# تقرير إنشاء قاعدة الإنتاج الرسمية', '', '- تم اعتماد المصدر المحدد من المستخدم.', '- لم توجد قاعدة إنتاج سابقة؛ تم إنشاء قاعدة `data/pess.db` رسميًا من المصدر المصحح.', f'- بصمة المصدر: `{hashlib.sha256(source_bytes).hexdigest()}`', f'- النسخة الاحتياطية السابقة: `{backup if backup else "لا توجد قاعدة سابقة"}`', '', '## النتائج', '', f'- العملاء: **{summary["customers"]}**', f'- العقود: **{summary["contracts"]}**', f'- الهواتف: **{summary["phones"]}**', f'- الدفعات والإلغاءات بعد التحويل: **{summary["payments"]}**', f'- إجمالي العقود: **{summary["total"]:.2f}**', f'- الخصومات: **{summary["discount"]:.2f}**', f'- صافي المبيعات: **{net_sales:.2f}**', f'- المقدمات: **{summary["down"]:.2f}**', f'- صافي الدفعات والإلغاءات: **{summary["payments_net"]:.2f}**', f'- صافي المحصل: **{net_paid:.2f}**', f'- المتبقي: **{remaining:.2f}**', f'- التكلفة: **{summary["cost"]:.2f}**', '', '## حالة التنفيذ', '', '**نجح التنفيذ داخل Transaction، وتم إنشاء قاعدة الإنتاج الرسمية بعد اجتياز فحوص العدد والروابط والمطابقة.**', '']).replace('Decimal(','Decimal('),encoding='utf-8')
print(DB)
print(REPORT)
print(summary)
print('net_sales',net_sales,'net_paid',net_paid,'remaining',remaining)
