
## تخزين Android باستخدام Realm
نسخة Android الجديدة تحتوي Realm Java فعليًا، وتخزن مستند PESS الرئيسي في `pess.realm` عبر جسر Native. عند أول تشغيل بعد الترقية، تُرحّل البيانات القديمة من localStorage إلى Realm تلقائيًا. نسخة الويب تبقى على IndexedDB، لأن Realm Native خاص بتطبيق Android.
