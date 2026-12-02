package com.pees.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.print.PrintAttributes;
import android.print.PrintManager;
import android.provider.MediaStore;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.ValueCallback;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import com.google.android.gms.auth.api.identity.AuthorizationClient;
import com.google.android.gms.auth.api.identity.AuthorizationRequest;
import com.google.android.gms.auth.api.identity.AuthorizationResult;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.common.api.Scope;

import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.FragmentActivity;
import androidx.room.Room;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import io.realm.Realm;
import io.realm.RealmConfiguration;

public class MainActivity extends FragmentActivity {
    private static final String REALM_NAME = "pess.realm";
    private static final long REALM_SCHEMA_VERSION = 1L;
    private static final int REQUEST_REALM_RESTORE = 7401;
    private static final int REQUEST_WEB_FILE = 7402;
    private static final int REQUEST_GOOGLE_AUTH = 7403;
    private WebView webView;
    private boolean realmAvailable = false;
    private boolean roomAvailable = false;
    private PessRoomDatabase roomDatabase;
    private ValueCallback<Uri[]> webFileCallback;
    private final ExecutorService realmExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService roomExecutor = Executors.newSingleThreadExecutor();
    private boolean googleRestoreAfterAuth = false;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        Realm.init(this);
        try {
            initializeSecureRealm();
            realmAvailable = true;
        } catch (Exception error) {
            realmAvailable = false;
            android.util.Log.e("PESS", "Realm unavailable; using WebView fallback storage", error);
            Toast.makeText(this, "سيعمل التطبيق بالتخزين المحلي البديل", Toast.LENGTH_LONG).show();
        }

        try {
            roomDatabase = Room.databaseBuilder(getApplicationContext(), PessRoomDatabase.class, "pess-room.db")
                    .fallbackToDestructiveMigration()
                    .build();
            roomAvailable = true;
        } catch (Exception error) {
            roomAvailable = false;
            android.util.Log.e("PESS", "Room unavailable", error);
        }

        webView = new WebView(this);
        webView.setWebViewClient(new WebViewClient());
        webView.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (webFileCallback != null) webFileCallback.onReceiveValue(null);
                webFileCallback = callback;
                try {
                    Intent chooser = params.createIntent();
                    chooser.addCategory(Intent.CATEGORY_OPENABLE);
                    startActivityForResult(chooser, REQUEST_WEB_FILE);
                } catch (Exception error) {
                    webFileCallback = null;
                    callback.onReceiveValue(null);
                    Toast.makeText(MainActivity.this, "تعذر فتح منتقي الملفات", Toast.LENGTH_SHORT).show();
                }
                return true;
            }
        });
        webView.addJavascriptInterface(new NativeBridge(this), "AndroidBridge");

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setBuiltInZoomControls(false);

        String serverUrl = BuildConfig.SERVER_URL;
        webView.loadUrl(serverUrl.isEmpty() ? "file:///android_asset/index.html" : serverUrl);
        setContentView(webView);
    }

    /** Initializes the encrypted Realm and migrates the legacy plaintext file once. */
    private void initializeSecureRealm() throws Exception {
        byte[] key = RealmKeyStore.getOrCreateRealmKey(this);
        RealmConfiguration plainConfig = new RealmConfiguration.Builder()
                .name(REALM_NAME)
                .schemaVersion(REALM_SCHEMA_VERSION)
                .build();
        RealmConfiguration encryptedConfig = new RealmConfiguration.Builder()
                .name(REALM_NAME)
                .schemaVersion(REALM_SCHEMA_VERSION)
                .encryptionKey(key)
                .build();

        File plainFile = new File(plainConfig.getPath());
        File encryptedFile = new File(encryptedConfig.getPath());
        if (!encryptedFile.exists() && plainFile.exists() && plainFile.length() > 0) {
            migrateRealmToEncrypted(plainConfig, encryptedConfig, key);
        }
        Realm.setDefaultConfiguration(encryptedConfig);
    }

    /**
     * Converts the existing plaintext Realm to an encrypted Realm without deleting
     * the source until the encrypted copy has been validated successfully.
     */
    private void migrateRealmToEncrypted(
            RealmConfiguration plainConfig,
            RealmConfiguration encryptedConfig,
            byte[] encryptionKey) throws Exception {
        File source = new File(plainConfig.getPath());
        File destination = new File(encryptedConfig.getPath());
        File temporary = new File(destination.getParentFile(), destination.getName() + ".migrating");
        File safety = new File(source.getParentFile(), source.getName() + ".plaintext.backup");
        deleteIfExists(temporary);

        try {
            try (Realm plainRealm = Realm.getInstance(plainConfig)) {
                plainRealm.writeEncryptedCopyTo(temporary, encryptionKey);
            }

            validateEncryptedRealmFile(temporary, encryptionKey);

            if (!source.renameTo(safety)) {
                throw new IOException("تعذر إنشاء نسخة أمان من Realm القديمة");
            }
            if (!temporary.renameTo(destination)) {
                source.renameTo(safety);
                throw new IOException("تعذر تثبيت Realm المشفرة");
            }

            // The encrypted copy is valid, so remove the plaintext safety copy.
            deleteIfExists(safety);
            getSharedPreferences("pess_secure_storage", MODE_PRIVATE)
                    .edit()
                    .putBoolean("realm_encryption_migrated", true)
                    .apply();
        } catch (Exception error) {
            deleteIfExists(temporary);
            if (safety.exists() && !source.exists()) safety.renameTo(source);
            throw error;
        }
    }

    private void validateEncryptedRealmFile(File file, byte[] encryptionKey) throws Exception {
        RealmConfiguration validationConfig = new RealmConfiguration.Builder()
                .name(file.getName())
                .directory(file.getParentFile())
                .schemaVersion(REALM_SCHEMA_VERSION)
                .encryptionKey(encryptionKey)
                .build();
        try (Realm ignored = Realm.getInstance(validationConfig)) {
            // Opening the file with the key validates the encryption header and schema.
        }
        deleteIfExists(new File(file.getParentFile(), file.getName() + ".lock"));
    }

    private static void deleteIfExists(File file) {
        if (file != null && file.exists() && !file.delete()) {
            file.deleteOnExit();
        }
    }

    /**
     * Receives a .realm file from Android's document picker.
     */
    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_WEB_FILE) {
            if (webFileCallback != null) {
                Uri[] result = resultCode == RESULT_OK && data != null && data.getData() != null
                        ? new Uri[]{data.getData()} : null;
                webFileCallback.onReceiveValue(result);
                webFileCallback = null;
            }
            return;
        }
        if (requestCode == REQUEST_GOOGLE_AUTH) {
            try {
                AuthorizationResult result = Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(data);
                String token = result.getAccessToken();
                if (token == null || token.trim().isEmpty()) throw new IllegalStateException("لم يتم الحصول على رمز Google");
                if (googleRestoreAfterAuth) downloadGoogleRealm(token); else uploadGoogleRealm(token);
            } catch (Exception error) {
                notifyRealmResult(false, "تعذر تفويض Google Drive: " + safeMessage(error));
            }
            return;
        }
        if (requestCode != REQUEST_REALM_RESTORE || resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        Uri selected = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(
                    selected,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
            );
        } catch (Exception ignored) {
            // Some document providers do not support persistable permissions.
        }
        restoreRealmFromUri(selected);
    }

    /**
     * Validates a selected Realm file off the UI thread, then replaces the current file.
     */
    private void restoreRealmFromUri(final Uri selected) {
        realmExecutor.execute(() -> {
            File imported = new File(getCacheDir(), "pess-import-" + System.currentTimeMillis() + ".realm");
            try {
                copyUriToFile(selected, imported);
                replaceRealmFromFile(imported);
            } catch (Exception error) {
                imported.delete();
                notifyRealmResult(false, "تعذر استيراد نسخة Realm: " + safeMessage(error));
            }
        });
    }

    private void restoreRealmFromFile(final File imported) {
        realmExecutor.execute(() -> {
            try {
                replaceRealmFromFile(imported);
            } catch (Exception error) {
                imported.delete();
                notifyRealmResult(false, "تعذر استعادة نسخة Google Drive: " + safeMessage(error));
            }
        });
    }

    private void replaceRealmFromFile(File imported) throws Exception {
        File safety = new File(getCacheDir(), "pess-before-restore-" + System.currentTimeMillis() + ".realm");
        boolean deleted = false;
        try {
            validateRealmFile(imported);
            RealmConfiguration currentConfig = Realm.getDefaultConfiguration();
            if (currentConfig == null) throw new IllegalStateException("Realm configuration unavailable");
            try (Realm current = Realm.getDefaultInstance()) { current.writeCopyTo(safety); }
            Realm.deleteRealm(currentConfig);
            deleted = true;
            copyFile(imported, new File(currentConfig.getPath()));
            imported.delete();
            safety.delete();
            notifyRealmResult(true, "تم استيراد نسخة Realm بنجاح. سيتم تحديث التطبيق");
        } catch (Exception error) {
            if (deleted && safety.exists()) {
                try {
                    Realm.deleteRealm(Realm.getDefaultConfiguration());
                    copyFile(safety, new File(Realm.getDefaultConfiguration().getPath()));
                } catch (Exception ignored) { }
            }
            safety.delete();
            throw error;
        }
    }

    /**
     * Opens a temporary Realm with the same schema. If it opens successfully, the file is valid.
     */
    private void validateRealmFile(File file) throws Exception {
        byte[] encryptionKey = RealmKeyStore.getOrCreateRealmKey(this);
        RealmConfiguration validationConfig = new RealmConfiguration.Builder()
                .name(file.getName())
                .directory(file.getParentFile())
                .schemaVersion(REALM_SCHEMA_VERSION)
                .encryptionKey(encryptionKey)
                .build();
        try (Realm validationRealm = Realm.getInstance(validationConfig)) {
            if (validationRealm.where(RealmDocument.class).count() < 0) {
                throw new IOException("ملف Realm غير صالح");
            }
            // The imported file is only validated; it is not deleted here.
        }
    }

    private void copyUriToFile(Uri source, File destination) throws IOException {
        try (InputStream input = getContentResolver().openInputStream(source);
             OutputStream output = new FileOutputStream(destination)) {
            if (input == null) throw new IOException("تعذر فتح الملف المختار");
            byte[] buffer = new byte[1024 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            output.flush();
        }
    }

    private static void copyFile(File source, File destination) throws IOException {
        File parent = destination.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("تعذر إنشاء مجلد Realm");
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Files.copy(source.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } else {
            try (InputStream input = new FileInputStream(source);
                 OutputStream output = new FileOutputStream(destination)) {
                byte[] buffer = new byte[1024 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            }
        }
    }

    private void notifyRealmResult(boolean success, String message) {
        runOnUiThread(() -> {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
            if (webView != null) {
                String js = "window.dispatchEvent(new CustomEvent('pess-realm-restore',{" +
                        "detail:{ok:" + success + ",message:" + quoteJs(message) + "}}));";
                webView.evaluateJavascript(js, null);
                if (success) webView.postDelayed(() -> webView.reload(), 800);
            }
        });
    }

    private static String quoteJs(String value) {
        return "\"" + String.valueOf(value)
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r") + "\"";
    }

    private static String safeMessage(Exception error) {
        String message = error.getMessage();
        return message == null || message.trim().isEmpty() ? error.getClass().getSimpleName() : message;
    }

    private void authorizeGoogleDrive(boolean restore) {
        googleRestoreAfterAuth = restore;
        AuthorizationRequest request = AuthorizationRequest.builder()
                .setRequestedScopes(java.util.Collections.singletonList(new Scope(GoogleDriveBackup.scope())))
                .build();
        Identity.getAuthorizationClient(this).authorize(request)
                .addOnSuccessListener(result -> {
                    try {
                        if (result.hasResolution()) {
                            startIntentSenderForResult(result.getPendingIntent().getIntentSender(), REQUEST_GOOGLE_AUTH, null, 0, 0, 0);
                        } else {
                            String token = result.getAccessToken();
                            if (token == null || token.trim().isEmpty()) throw new IllegalStateException("لم يتم الحصول على رمز Google");
                            if (googleRestoreAfterAuth) downloadGoogleRealm(token); else uploadGoogleRealm(token);
                        }
                    } catch (Exception error) {
                        notifyRealmResult(false, "تعذر بدء تفويض Google Drive: " + safeMessage(error));
                    }
                })
                .addOnFailureListener(error -> notifyRealmResult(false, "فشل ربط Google Drive: " + error.getMessage()));
    }

    private void uploadGoogleRealm(String token) {
        GoogleDriveBackup.uploadLatestRealm(Realm.getDefaultConfiguration(), this, token, getCacheDir(),
                new GoogleDriveBackup.Callback<GoogleDriveBackup.DriveFile>() {
                    @Override public void onSuccess(GoogleDriveBackup.DriveFile file) { notifyRealmResult(true, "تم رفع النسخة إلى Google Drive: " + file.name); }
                    @Override public void onError(Exception error) { notifyRealmResult(false, "فشل رفع النسخة: " + safeMessage(error)); }
                });
    }

    private void downloadGoogleRealm(String token) {
        GoogleDriveBackup.downloadLatestRealm(token, getCacheDir(),
                new GoogleDriveBackup.Callback<File>() {
                    @Override public void onSuccess(File file) {
                        runOnUiThread(() -> new AlertDialog.Builder(MainActivity.this)
                                .setTitle("استعادة من Google Drive")
                                .setMessage("سيتم استبدال Realm الحالية بالنسخة السحابية. هل تريد المتابعة؟")
                                .setNegativeButton("إلغاء", (dialog, which) -> file.delete())
                                .setPositiveButton("استعادة", (dialog, which) -> restoreRealmFromFile(file))
                                .show());
                    }
                    @Override public void onError(Exception error) { notifyRealmResult(false, "فشل تنزيل النسخة: " + safeMessage(error)); }
                });
    }

    @Override protected void onDestroy() {
        realmExecutor.shutdownNow();
        roomExecutor.shutdownNow();
        if (webView != null) webView.destroy();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (webView != null && webView.canGoBack()) webView.goBack(); else super.onBackPressed();
    }

    public final class NativeBridge {
        private final WeakReference<Context> contextRef;

        NativeBridge(Context context) {
            this.contextRef = new WeakReference<>(context.getApplicationContext());
        }

        @JavascriptInterface
        public String realmLoad() {
            if (!realmAvailable) return "";
            try (Realm realm = Realm.getDefaultInstance()) {
                RealmDocument doc = realm.where(RealmDocument.class).equalTo("id", "main").findFirst();
                return doc == null ? "" : doc.getPayload();
            } catch (Exception e) {
                return "";
            }
        }

        @JavascriptInterface
        public boolean realmSave(final String payload) {
            if (!realmAvailable) return false;
            if (payload == null || payload.length() == 0) return false;
            try (Realm realm = Realm.getDefaultInstance()) {
                realm.executeTransaction(r -> {
                    RealmDocument doc = r.where(RealmDocument.class).equalTo("id", "main").findFirst();
                    if (doc == null) doc = r.createObject(RealmDocument.class, "main");
                    doc.setPayload(payload);
                    doc.setUpdatedAt(System.currentTimeMillis());
                });
                return true;
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface
        public String realmStatus() {
            if (!realmAvailable) return "unavailable";
            try (Realm realm = Realm.getDefaultInstance()) {
                RealmDocument doc = realm.where(RealmDocument.class).equalTo("id", "main").findFirst();
                return doc == null ? "empty" : "ready";
            } catch (Exception e) {
                return "error";
            }
        }

        @JavascriptInterface
        public boolean roomAvailable() { return roomAvailable && roomDatabase != null; }

        @JavascriptInterface
        public String roomLoad() {
            if (!roomAvailable || roomDatabase == null) return "";
            try {
                RoomDocument document = roomExecutor.submit(() -> roomDatabase.documents().find("main"))
                        .get(10, TimeUnit.SECONDS);
                return document == null || document.payload == null ? "" : document.payload;
            } catch (Exception error) { return ""; }
        }

        @JavascriptInterface
        public boolean roomSave(String payload) {
            if (!roomAvailable || roomDatabase == null || payload == null || payload.isEmpty()) return false;
            try {
                roomExecutor.submit(() -> roomDatabase.documents().save(
                        new RoomDocument("main", payload, System.currentTimeMillis())
                )).get(10, TimeUnit.SECONDS);
                return true;
            } catch (Exception error) {
                android.util.Log.e("PESS", "Room save failed", error);
                return false;
            }
        }

        @JavascriptInterface
        public String roomStatus() {
            if (!roomAvailable || roomDatabase == null) return "unavailable";
            try {
                RoomDocument document = roomExecutor.submit(() -> roomDatabase.documents().find("main"))
                        .get(10, TimeUnit.SECONDS);
                return document == null ? "ready:empty" : "ready:" + document.updatedAt;
            } catch (Exception error) { return "error:" + error.getClass().getSimpleName(); }
        }

        /**
         * Creates a consistent Realm copy and stores it in Downloads/PESS.
         */
        @JavascriptInterface
        public void exportRealmBackup() {
            realmExecutor.execute(() -> {
                File temporary = new File(getCacheDir(), "pess-export-" + System.currentTimeMillis() + ".realm");
                try {
                    byte[] encryptionKey = RealmKeyStore.getOrCreateRealmKey(MainActivity.this);
                    try (Realm realm = Realm.getDefaultInstance()) {
                        realm.writeEncryptedCopyTo(temporary, encryptionKey);
                    }
                    String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
                    String name = "PESS-Realm-Backup-" + stamp + ".realm";
                    saveToDownloads(temporary, name, "application/octet-stream");
                    temporary.delete();
                    notifyRealmResult(true, "تم تصدير نسخة Realm إلى Downloads/PESS");
                } catch (Exception error) {
                    temporary.delete();
                    notifyRealmResult(false, "تعذر تصدير نسخة Realm: " + safeMessage(error));
                }
            });
        }

        /**
         * Opens Android's file picker. The selected file is handled in onActivityResult().
         */
        @JavascriptInterface
        public void requestRealmRestore() {
            runOnUiThread(() -> {
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("application/octet-stream");
                intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/octet-stream", "application/*", "*/*"});
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                startActivityForResult(intent, REQUEST_REALM_RESTORE);
            });
        }

        @JavascriptInterface
        public void uploadBackupToGoogleDrive() { runOnUiThread(() -> authorizeGoogleDrive(false)); }

        @JavascriptInterface
        public void restoreBackupFromGoogleDrive() { runOnUiThread(() -> authorizeGoogleDrive(true)); }

        @JavascriptInterface
        public void openWhatsApp(String phone, String message) {
            runOnUiThread(() -> {
                String number = String.valueOf(phone == null ? "" : phone).replaceAll("[^0-9]", "");
                if (number.length() == 9) number = "967" + number;
                try {
                    Uri uri = Uri.parse("https://wa.me/" + number + "?text=" + Uri.encode(message == null ? "" : message));
                    startActivity(new Intent(Intent.ACTION_VIEW, uri));
                } catch (Exception error) {
                    Toast.makeText(MainActivity.this, "تطبيق WhatsApp غير متاح", Toast.LENGTH_LONG).show();
                }
            });
        }

        @JavascriptInterface
        public void shareText(String title, String message, String phone) {
            runOnUiThread(() -> {
                Intent send = new Intent(Intent.ACTION_SEND);
                send.setType("text/plain");
                send.putExtra(Intent.EXTRA_SUBJECT, title == null ? "كشف حساب" : title);
                send.putExtra(Intent.EXTRA_TEXT, message == null ? "" : message);
                String number = String.valueOf(phone == null ? "" : phone).replaceAll("[^0-9]", "");
                if (number.length() == 9) number = "967" + number;
                if (!number.isEmpty()) send.putExtra("address", number);
                try {
                    startActivity(Intent.createChooser(send, "اختيار تطبيق لإرسال كشف الحساب"));
                } catch (Exception error) {
                    Toast.makeText(MainActivity.this, "تعذر فتح قائمة المشاركة", Toast.LENGTH_LONG).show();
                }
            });
        }

        @JavascriptInterface
        public void authenticateBiometric() {
            runOnUiThread(() -> {
                int availability = BiometricManager.from(MainActivity.this)
                        .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG);
                if (availability != BiometricManager.BIOMETRIC_SUCCESS) {
                    dispatchBiometric(false, "البصمة غير متاحة أو لم يتم إعدادها في الهاتف");
                    return;
                }
                ExecutorService executor = Executors.newSingleThreadExecutor();
                BiometricPrompt prompt = new BiometricPrompt(
                        MainActivity.this,
                        ContextCompat.getMainExecutor(MainActivity.this),
                        new BiometricPrompt.AuthenticationCallback() {
                            @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                                dispatchBiometric(true, "تم التحقق بالبصمة");
                                executor.shutdown();
                            }
                            @Override public void onAuthenticationFailed() {
                                dispatchBiometric(false, "لم يتم التعرف على البصمة");
                            }
                            @Override public void onAuthenticationError(int errorCode, CharSequence errString) {
                                dispatchBiometric(false, String.valueOf(errString));
                                executor.shutdown();
                            }
                        });
                BiometricPrompt.PromptInfo info = new BiometricPrompt.PromptInfo.Builder()
                        .setTitle("تسجيل الدخول إلى PESS")
                        .setSubtitle("استخدم بصمة الهاتف لفتح التطبيق")
                        .setNegativeButtonText("استخدام رمز الدخول")
                        .build();
                prompt.authenticate(info);
            });
        }

        private void dispatchBiometric(boolean ok, String message) {
            runOnUiThread(() -> {
                if (webView == null) return;
                String js = "window.dispatchEvent(new CustomEvent('pess-biometric-result',{detail:{ok:" + ok + ",message:" + quoteJs(message) + "}}));";
                webView.evaluateJavascript(js, null);
            });
        }

        /** Opens Android's print dialog for the currently rendered RTL statement/report. */
        @JavascriptInterface
        public void printPage() {
            runOnUiThread(() -> {
                try {
                    PrintManager printManager = (PrintManager) getSystemService(PRINT_SERVICE);
                    if (printManager == null) throw new IllegalStateException("خدمة الطباعة غير متاحة");
                    printManager.print(
                            "PESS-كشف-حساب",
                            webView.createPrintDocumentAdapter("PESS-كشف-حساب"),
                            new PrintAttributes.Builder()
                                    .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                                    .setColorMode(PrintAttributes.COLOR_MODE_COLOR)
                                    .build()
                    );
                } catch (Exception error) {
                    Toast.makeText(MainActivity.this, "تعذر فتح الطباعة: " + safeMessage(error), Toast.LENGTH_LONG).show();
                }
            });
        }

        @JavascriptInterface
        public void saveFile(String requestedName, String mime, String encoded) {
            Context context = contextRef.get();
            if (context == null) return;
            try {
                String name = requestedName == null ? "PESS-backup.bin" : requestedName.replaceAll("[^\\p{L}\\p{N}._-]", "_");
                byte[] data = Base64.decode(encoded, Base64.DEFAULT);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Downloads.DISPLAY_NAME, name);
                    values.put(MediaStore.Downloads.MIME_TYPE, mime == null ? "application/octet-stream" : mime);
                    values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/PESS");
                    values.put(MediaStore.Downloads.IS_PENDING, 1);
                    Uri uri = context.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                    if (uri == null) throw new IllegalStateException("Downloads provider unavailable");
                    try (OutputStream out = context.getContentResolver().openOutputStream(uri)) {
                        if (out == null) throw new IllegalStateException("Cannot open download");
                        out.write(data);
                    }
                    values.clear();
                    values.put(MediaStore.Downloads.IS_PENDING, 0);
                    context.getContentResolver().update(uri, values, null, null);
                } else {
                    File dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                    if (dir == null) throw new IllegalStateException("Downloads directory unavailable");
                    if (!dir.exists() && !dir.mkdirs()) throw new IllegalStateException("Cannot create Downloads directory");
                    try (FileOutputStream out = new FileOutputStream(new File(dir, name))) { out.write(data); }
                }
                Toast.makeText(context, "تم حفظ الملف في مجلد Downloads/PESS", Toast.LENGTH_LONG).show();
            } catch (Exception e) {
                Toast.makeText(context, "تعذر حفظ الملف: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        }
    }

    private void saveToDownloads(File source, String name, String mime) throws IOException {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, name);
            values.put(MediaStore.Downloads.MIME_TYPE, mime);
            values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/PESS");
            values.put(MediaStore.Downloads.IS_PENDING, 1);
            Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new IOException("Downloads provider unavailable");
            try (InputStream input = new FileInputStream(source);
                 OutputStream output = getContentResolver().openOutputStream(uri)) {
                if (output == null) throw new IOException("Cannot open download");
                byte[] buffer = new byte[1024 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            }
            values.clear();
            values.put(MediaStore.Downloads.IS_PENDING, 0);
            getContentResolver().update(uri, values, null, null);
        } else {
            File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (dir == null) throw new IOException("Downloads directory unavailable");
            if (!dir.exists() && !dir.mkdirs()) throw new IOException("Cannot create Downloads directory");
            copyFile(source, new File(dir, name));
        }
    }
}
