# PESS Android

## البناء

```bash
./gradlew assembleDebug
```

لربط الخادم السحابي مسبقًا:

```bash
./gradlew assembleDebug -PserverUrl=https://your-domain.example
```

## التخزين المحلي Realm

نسخة Android تستخدم Realm Java فعليًا لتخزين مستند PESS الرئيسي داخل ملف Realm باسم `pess.realm`. يتم الوصول إليه من واجهة JavaScript عبر `AndroidBridge.realmLoad()` و`AndroidBridge.realmSave()`، وتظهر حالة التخزين داخل التطبيق باسم «Realm DB محلي».

عند الترقية من APK قديم، يقرأ التطبيق البيانات القديمة من localStorage كمسار ترحيل لمرة واحدة، ثم يحفظها تلقائيًا في Realm. بعد ذلك تكون قراءات وكتابات البيانات الرئيسية عبر Realm؛ أما نسخة الويب فتستمر باستخدام IndexedDB لأنها لا تملك طبقة Android Native.

تظل النسخ الاحتياطية JSON وAES-256 متاحة من «المزيد ← مركز الأمان»، وتحفظ ملفات التصدير في `Downloads/PESS/`.
