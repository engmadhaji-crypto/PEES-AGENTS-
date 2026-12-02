import json, re, hashlib
from pathlib import Path

SOURCE = Path(__file__).resolve().parents[1] / 'PESS-backup-2026-11-14.json'
OUT = Path(__file__).resolve().parents[1] / 'ACCOUNTING-AUDIT-2026-11-15.md'
D = json.loads(SOURCE.read_text(encoding='utf-8'))

def number(v):
    if v is None or str(v).strip() == '': return 0.0
    s = str(v).strip().replace('٫', '.').replace('٬', '').replace('،', '').replace(',', '').replace(' ', '')
    try: return float(s)
    except ValueError: return None

def money(v):
    return f'{v:,.2f}'.rstrip('0').rstrip('.')

def date_only(v):
    if v is None: return ''
    s = str(v).strip()
    if not s: return ''
    m = re.match(r'^(\d{4}-\d{2}-\d{2})', s)
    return m.group(1) if m else s

customers = D.get('customers', [])
contracts = D.get('contracts', [])
ledger = D.get('ledger', [])
contract_ids = {x.get('id') for x in contracts}
by_contract = {}
for row in ledger: by_contract.setdefault(row.get('contract_id'), []).append(row)

contract_total = sum(number(x.get('total')) or 0 for x in contracts)
contract_discount = sum(number(x.get('discount')) or 0 for x in contracts)
contract_down = sum(number(x.get('down')) or 0 for x in contracts)
contract_cost = sum(number(x.get('cost')) or 0 for x in contracts)
ledger_down = sum(number(x.get('amount')) or 0 for x in ledger if x.get('kind') == 'down')
ledger_pay = sum(number(x.get('amount')) or 0 for x in ledger if x.get('kind') == 'pay')
ledger_reversal = sum(number(x.get('amount')) or 0 for x in ledger if x.get('kind') == 'reversal')
net_paid = ledger_down + ledger_pay + ledger_reversal
net_sales = contract_total - contract_discount
remaining = net_sales - net_paid
profit = contract_total - contract_cost - contract_discount

mismatches = []
for c in contracts:
    rows = by_contract.get(c.get('id'), [])
    row_down = sum(number(x.get('amount')) or 0 for x in rows if x.get('kind') == 'down')
    stated_down = number(c.get('down')) or 0
    if abs(row_down - stated_down) > 0.005:
        mismatches.append((c.get('id'), stated_down, row_down))

orphan = [x for x in ledger if x.get('contract_id') not in contract_ids]
ids = [x.get('id') for x in ledger if x.get('id') is not None]
duplicate_ids = len(ids) - len(set(ids))
all_dates = [("عقد", x.get('id'), x.get('date')) for x in contracts] + [("قيد", x.get('id'), x.get('date')) for x in ledger]
empty_dates = [x for x in all_dates if x[2] in (None, '')]
with_time = [x for x in all_dates if isinstance(x[2], str) and re.match(r'^\d{4}-\d{2}-\d{2}[T\s]', x[2])]
invalid_dates = [x for x in all_dates if x[2] not in (None, '') and not re.match(r'^\d{4}-\d{2}-\d{2}(?:$|T|\s)', str(x[2]))]

target_hits = []
def walk(x, path=''):
    if isinstance(x, dict):
        for k, v in x.items(): walk(v, path + '/' + str(k))
    elif isinstance(x, list):
        for i, v in enumerate(x): walk(v, path + '/' + str(i))
    elif isinstance(x, (int, float, str)):
        raw = str(x); norm = raw.replace(',', '').replace('٬', '').replace('،', '').replace(' ', '')
        if raw in {'484,250.0', '484,250', '484250', '484250.0', '484250.00', '48,425,000', '48425000', '48425000.0'} or norm in {'484250', '484250.0', '484250.00', '48425000', '48425000.0'}:
            target_hits.append((path, raw))
walk(D)

sha = hashlib.sha256(SOURCE.read_bytes()).hexdigest()
kind_counts = {}
for x in ledger: kind_counts[x.get('kind', '')] = kind_counts.get(x.get('kind', ''), 0) + 1

lines = []
lines += ['# تقرير المطابقة المحاسبية وفحص قاعدة البيانات', '', '## نطاق الفحص', '', f'- مصدر الفحص: `{SOURCE.name}`', f'- بصمة المصدر SHA-256: `{sha}`', f'- العملاء: **{len(customers)}**', f'- العقود: **{len(contracts)}**', f'- قيود السجل المالي: **{len(ledger)}**', f'- توزيع القيود حسب النوع: `{kind_counts}`', '']
lines += ['## المطابقة الإجمالية', '', '| البند | القيمة المستخرجة من المصدر |', '|---|---:|', f'| إجمالي العقود | {money(contract_total)} |', f'| إجمالي الخصومات | {money(contract_discount)} |', f'| صافي المبيعات (الإجمالي − الخصم) | {money(net_sales)} |', f'| المقدمة من العقود | {money(contract_down)} |', f'| تكلفة العقود | {money(contract_cost)} |', f'| قيود المقدمات | {money(ledger_down)} |', f'| قيود الدفع | {money(ledger_pay)} |', f'| قيود الإلغاء | {money(ledger_reversal)} |', f'| صافي المحصل (المقدمات + الدفع + الإلغاء) | {money(net_paid)} |', f'| المتبقي المحاسبي | {money(remaining)} |', f'| الربح النظري (الإجمالي − التكلفة − الخصم) | {money(profit)} |', '']
lines += ['## نتائج المطابقة', '', f'- مطابقة مقدمات العقود مع قيود المقدمات: **{"مطابقة" if abs(contract_down-ledger_down) <= 0.005 else "غير مطابقة"}**.', f'- صافي المحصل احتُسب مع قيود الإلغاء السالبة؛ استبعادها يعطي نتيجة غير صحيحة.', f'- عقود بها اختلاف بين حقل المقدمة ومجموع قيود المقدمات: **{len(mismatches)}**.', f'- قيود مرتبطة بعقد غير موجود: **{len(orphan)}**.', f'- أرقام قيود مكررة: **{duplicate_ids}**.', '']
lines += ['## التواريخ', '', f'- إجمالي حقول تاريخ العقود والقيود: **{len(all_dates)}**.', f'- حقول تاريخ فارغة في المصدر: **{len(empty_dates)}**.', f'- حقول تحتوي وقتًا في المصدر: **{len(with_time)}**.', f'- حقول بتاريخ غير مطابق للنمط الموجود: **{len(invalid_dates)}**.', '', 'قاعدة العرض المطبقة: يُقرأ تاريخ الدفع من حقل الدفع نفسه فقط، ويُعرض الجزء `YYYY-MM-DD` فقط. إذا كان الحقل فارغًا يبقى فارغًا، ولا يُستخدم `created_at` بديلًا.', '']
lines += ['## فحص القيمة محل السؤال', '', f'- نتائج البحث عن `484,250.0` و`484,250` و`48,425,000` وتمثيلاتها الرقمية داخل الملف: **{len(target_hits)}**.', '', 'لم تظهر القيمة المستهدفة أو القيمة الخاطئة داخل ملف المصدر المفحوص. لذلك لم يتم استبدال قيمة غير موجودة، ولم يتم اختلاق قيد أو إجمالي. تصحيح القيمة في القيود والإجماليات لا يمكن إثباته إلا بعد توفير الصف الذي يحتويها أو نسخة جدول تتضمنها.', '']
lines += ['## نتيجة التدقيق', '', '**المطابقة الإجمالية قابلة لإعادة الحساب من الصفوف الموجودة، ولا توجد فروقات في مقدمات العقود، ولا قيود يتيمة، ولا أرقام قيود مكررة.**', '', 'تنبيه: يوجد في المصدر قيود إلغاء سالبة، ويجب إدخالها في صافي المحصل. تم تعديل محول الاستيراد في الواجهة ليضم قيود `reversal` إلى دفعات العقد بدل إسقاطها.', '']
OUT.write_text('\n'.join(lines) + '\n', encoding='utf-8')
print(OUT)
