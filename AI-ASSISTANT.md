# مساعد PESS الذكي مع Gemini

أضيفت طبقة مساعد ذكي إلى `server.js` عبر الوحدة `ai-assistant.js`. يقرأ المساعد من `readAll()` الذي يكوّن نفس نموذج JSON المستخدم في التطبيق، ولا يعتمد على مصدر خارجي للإجابة عن العملاء والعقود. الواجهة متاحة من `/ai-assistant.html`.

## الإعداد

استخدم Node.js 22.12 أو أحدث، ثم عرّف المتغيرات خارج المستودع:

```bash
export GEMINI_API_KEY='ضع-مفتاح-Gemini-هنا'
export GEMINI_MODEL='gemini-2.5-flash'
export PESS_TOKEN='رمز-الوصول-القوي'
export PESS_AI_SECRET='سر-مختلف-لتوقيع-الموافقات'
export PESS_DEFAULT_ROLE='viewer'
# Optional production mapping from x-token values to roles:
# export PESS_USER_ROLES='{"staff-token":"staff","admin-token":"admin"}'
export PESS_ORIGINS='https://example.com'
export NODE_ENV=production
node --no-warnings server.js
```

لا تضع `GEMINI_API_KEY` أو `PESS_TOKEN` في `index.html` أو في Git أو في APK. في الإنتاج يرفض الخادم التشغيل دون `PESS_TOKEN`.

## المسارات

كل مسارات `/api/ai/*` تستخدم رأس المصادقة الحالي `x-token` عندما يكون `PESS_TOKEN` مضبوطًا.

### قراءة واستشارة

```http
POST /api/ai/query
Content-Type: application/json
x-token: ...

{"message":"ما حالة العميل رقم 12 والعقود والدفعات المسجلة له؟"}
```

الاستجابة تتضمن `answer` و`facts` و`missing` و`matchedCount` و`sources`. إذا لم توجد المعلومة في السجلات، يجب أن تظهر في `missing` ولا يُسمح للمساعد بتخمينها.

### المحادثة متعددة الأدوار والأوامر السريعة

```http
POST /api/ai/chat
Content-Type: application/json
x-token: ...
x-ai-session: session-id

{"sessionId":"session-id","message":"اعرض لي الدفعات الأخيرة للعميل"}
```

يحفظ الخادم آخر 20 رسالة في ذاكرة الجلسة. لمسحها استخدم `POST /api/ai/session/clear`. وتتوفر الأوامر السريعة عبر `POST /api/ai/quick` بالقيم `expiring_contracts` و`monthly_payments` و`followups`.

### إعداد تعديل دون حفظ

```http
POST /api/ai/proposal
Content-Type: application/json
x-token: ...

{"instruction":"أضف عميلاً باسم شركة المثال ورقم الهاتف 777000000"}
```

يُرجع الخادم `proposal` قابلًا للمراجعة و`confirmationToken` مؤقتًا. ويحتوي المقترح أيضًا على كائن العملية العام:

```json
{"operation":"INSERT","collection":"payments","record_id":null,"data":{}}
```

الأنواع التي تسمح بها الطبقة الحالية هي:

- `add_client`
- `update_client`
- `add_contract`
- `add_payment`

إذا كانت معلومة لازمة ناقصة يرجع `missing` ولا يصدر رمز موافقة صالحًا.

### تنفيذ بعد الموافقة الصريحة

بعد عرض المقترح للموظف وموافقته صراحة:

```http
POST /api/ai/commit
Content-Type: application/json
x-token: ...

{"confirmationToken":"...","confirm":true}
```

رمز الموافقة موقّع، صالح لمدة عشر دقائق، ومربوط برقم إصدار البيانات وقت إنشاء المقترح. إذا تغيرت البيانات قبل التنفيذ، يرجع الخادم `409 STALE_PROPOSAL` ويجب إنشاء مقترح جديد. لا يوجد مسار AI يكتب مباشرة دون هذا التأكيد.

الأدوار هي `viewer` للاستعلام فقط، و`staff` لإضافة العملاء والدفعات وتحديث بيانات الاتصال، و`admin` للعمليات الإدارية والعقود والدفعات القديمة. في الإنتاج تُقرأ الأدوار من `PESS_USER_ROLES` ولا يُعتمد على رأس يرسله العميل.

## ملاحظات أمنية

- الاتصال بـ Gemini يتم من الخادم فقط.
- تُزال أصول الشعار والختم والتوقيع والصور من السياق المرسل للنموذج.
- الإجابات والمقترحات مبنية على JSON النظام الحالي فقط.
- `writeAll` يُستدعى بعد التحقق من المقترح داخل الخادم ومعاملة SQLite الحالية.
- يجب تشغيل Backend خلف HTTPS ووضع `PESS_ORIGINS` على أصول الواجهة الفعلية بدل `*`.
- لاختبار المسارات دون استدعاء Gemini، شغّل الخادم دون `GEMINI_API_KEY` وتوقع `503 AI_NOT_CONFIGURED` لمساري القراءة والمقترحات.
