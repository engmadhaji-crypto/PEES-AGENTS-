# تقرير Migration تجريبي للمبالغ المالية

## حماية المصدر

- المصدر الأصلي لم يُعدّل.
- SHA-256 للمصدر: `529e526d00da49380874aa15b9e83c691da6fbb863d5b8cd705f7ba4eb34c1fa`
- نسخة JSON التجريبية: `trial-money-migration/PESS-backup-2026-11-14.scaled-trial.json`
- قاعدة SQLite التجريبية: `trial-money-migration/pess-scaled-trial.sqlite`

## الحقول المالية التي شملها التجريب

- `customers.credit`
- `contracts.total`
- `contracts.down`
- `contracts.discount`
- `contracts.cost`
- `ledger.amount` لجميع الأنواع `down`, `pay`, `reversal`

لم تتأثر المعرّفات أو الكميات أو الأشهر أو النسب أو أرقام الهواتف أو التواريخ أو المراجع.

## المجاميع قبل وبعد القسمة على 100

| الحقل | قبل | بعد |
|---|---:|---:|
| `clients.credit` | 0.00 | 0.00 |
| `contracts.total` | 4511070100.00 | 45110701.00 |
| `contracts.down` | 1727922500.00 | 17279225.00 |
| `contracts.discount` | 12239639.00 | 122396.39 |
| `contracts.cost` | 3805318050.00 | 38053180.50 |
| `ledger[down].amount` | 1727922500.00 | 17279225.00 |
| `ledger[pay].amount` | 2054390000.00 | 20543900.00 |
| `ledger[reversal].amount` | -66400039.00 | -664000.39 |

## المطابقة التجريبية بعد التصحيح

- صافي المبيعات التجريبي: **44988304.61**
- صافي المحصل التجريبي: **37159124.61**
- المتبقي التجريبي: **7829180.00**
- مطابقة مقدمات العقود مع قيود المقدمات: **مطابقة**

## فحوص Transaction

- client count: **نجح**
- contract count: **نجح**
- ledger count: **نجح**
- orphan ledger rows: **نجح**
- duplicate payment ids: **نجح**
- contract down equals ledger down: **نجح**
- all money columns decimal scale: **نجح**

## نتيجة التجربة

**نجحت Migration التجريبية على نسخة منفصلة، ولم يتم تغيير قاعدة الإنتاج أو ملف المصدر.**

هذه النتيجة لا تعتمد أي تصحيح نهائي على الإنتاج؛ يلزم اعتماد منفصل بعد مراجعة التقرير ونسخة التجربة.
