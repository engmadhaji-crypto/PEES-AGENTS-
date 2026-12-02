# Google Drive Backup

يحتوي التطبيق على `GoogleDriveBackup.java` لرفع أحدث نسخة Realm إلى مجلد Google Drive الخاص بالتطبيق `appDataFolder` وتنزيل أحدث نسخة منه. الوصول يتم عبر OAuth وبصلاحية:

```text
https://www.googleapis.com/auth/drive.appdata
```

## إعداد Google Cloud

1. أنشئ مشروعًا في Google Cloud Console.
2. فعّل Google Drive API.
3. أنشئ OAuth consent screen.
4. أنشئ Android OAuth Client باسم الحزمة `com.pees.app`.
5. أضف SHA-1 لشهادة توقيع APK.
6. ثبّت Google Play Services على الهاتف وسجّل الدخول بحساب Google.

## الاستخدام داخل التطبيق

من «المزيد ← مركز الأمان والحماية ← Google Drive»:

- **رفع النسخة السحابية**: ينشئ نسخة Realm متسقة ثم يرفعها.
- **استعادة من Google Drive**: ينزّل أحدث نسخة، يطلب تأكيدًا، يتحقق منها، ثم يستبدل Realm الحالية مع الاحتفاظ بنسخة تراجع مؤقتة.

الملفات داخل `appDataFolder` لا تظهر في واجهة Drive للمستخدم؛ هذا مقصود لحماية نسخ التطبيق. إذا أردت ملفات مرئية للمستخدم، استخدم `DriveScopes.DRIVE_FILE` ومجلدًا عاديًا بدل `appDataFolder`.
