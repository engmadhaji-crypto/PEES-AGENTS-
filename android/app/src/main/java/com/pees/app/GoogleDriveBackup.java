package com.pees.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import io.realm.Realm;
import io.realm.RealmConfiguration;

/**
 * Google Drive backup service for PESS Realm files.
 * Uses the hidden appDataFolder so the backup is private to this application.
 */
public final class GoogleDriveBackup {
    private static final String DRIVE_API = "https://www.googleapis.com/drive/v3/files";
    private static final String DRIVE_UPLOAD = "https://www.googleapis.com/upload/drive/v3/files";
    private static final String APP_DATA_SCOPE = "https://www.googleapis.com/auth/drive.appdata";
    private static final int CONNECT_TIMEOUT_MS = 30000;
    private static final int READ_TIMEOUT_MS = 120000;
    private static final int BUFFER_SIZE = 1024 * 1024;

    private GoogleDriveBackup() {}

    public static String scope() { return APP_DATA_SCOPE; }

    public interface Callback<T> {
        void onSuccess(T value);
        void onError(Exception error);
    }

    /** Creates a consistent Realm copy, then uploads it as a new Drive file. */
    public static void uploadLatestRealm(
            RealmConfiguration configuration,
            Context context,
            String accessToken,
            File workDir,
            Callback<DriveFile> callback) {
        new Thread(() -> {
            File localCopy = new File(workDir, "pess-drive-upload-" + System.currentTimeMillis() + ".realm");
            try {
                byte[] encryptionKey = RealmKeyStore.getOrCreateRealmKey(context);
                try (Realm realm = Realm.getInstance(configuration)) {
                    realm.writeEncryptedCopyTo(localCopy, encryptionKey);
                }
                String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
                DriveFile result = uploadFile(accessToken, localCopy, "PESS-Realm-Backup-" + stamp + ".realm");
                localCopy.delete();
                callback.onSuccess(result);
            } catch (Exception error) {
                localCopy.delete();
                callback.onError(error);
            }
        }, "pess-drive-upload").start();
    }

    /** Downloads the newest PESS Realm backup into workDir. */
    public static void downloadLatestRealm(
            String accessToken,
            File workDir,
            Callback<File> callback) {
        new Thread(() -> {
            File output = new File(workDir, "pess-drive-restore-" + System.currentTimeMillis() + ".realm");
            try {
                DriveFile newest = findNewest(accessToken);
                if (newest == null) throw new IOException("لم توجد نسخة Realm في Google Drive");
                downloadFile(accessToken, newest.id, output);
                callback.onSuccess(output);
            } catch (Exception error) {
                output.delete();
                callback.onError(error);
            }
        }, "pess-drive-download").start();
    }

    private static DriveFile uploadFile(String token, File source, String name) throws Exception {
        String boundary = "PESS_" + System.currentTimeMillis();
        URL url = new URL(DRIVE_UPLOAD + "?uploadType=multipart&fields=id,name,size,modifiedTime");
        HttpURLConnection connection = open(url, token, "POST");
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "multipart/related; boundary=" + boundary);
        String metadata = new JSONObject()
                .put("name", name)
                .put("parents", new JSONArray().put("appDataFolder"))
                .put("mimeType", "application/octet-stream")
                .toString();

        try (OutputStream out = connection.getOutputStream();
             InputStream in = new FileInputStream(source)) {
            write(out, "--" + boundary + "\r\n");
            write(out, "Content-Type: application/json; charset=UTF-8\r\n\r\n");
            write(out, metadata);
            write(out, "\r\n--" + boundary + "\r\n");
            write(out, "Content-Type: application/octet-stream\r\n\r\n");
            copy(in, out);
            write(out, "\r\n--" + boundary + "--\r\n");
        }
        return readDriveFile(connection, "فشل رفع النسخة إلى Google Drive");
    }

    private static DriveFile findNewest(String token) throws Exception {
        String query = "name contains 'PESS-Realm-Backup-' and trashed = false";
        String encoded = java.net.URLEncoder.encode(query, "UTF-8");
        URL url = new URL(DRIVE_API + "?spaces=appDataFolder&q=" + encoded
                + "&orderBy=modifiedTime%20desc&pageSize=20"
                + "&fields=files(id,name,size,modifiedTime,mimeType)");
        HttpURLConnection connection = open(url, token, "GET");
        String body = readBody(connection, "فشل البحث عن نسخ Google Drive");
        JSONArray files = new JSONObject(body).optJSONArray("files");
        if (files == null || files.length() == 0) return null;
        JSONObject item = files.getJSONObject(0);
        return DriveFile.from(item);
    }

    private static void downloadFile(String token, String id, File destination) throws IOException {
        URL url = new URL(DRIVE_API + "/" + java.net.URLEncoder.encode(id, "UTF-8") + "?alt=media");
        HttpURLConnection connection = open(url, token, "GET");
        try (InputStream in = checkedInput(connection, "فشل تنزيل نسخة Google Drive");
             OutputStream out = new FileOutputStream(destination)) {
            copy(in, out);
        }
    }

    private static HttpURLConnection open(URL url, String token, String method) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setRequestMethod(method);
        connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
        connection.setReadTimeout(READ_TIMEOUT_MS);
        connection.setRequestProperty("Authorization", "Bearer " + token);
        connection.setRequestProperty("Accept", "application/json");
        return connection;
    }

    private static DriveFile readDriveFile(HttpURLConnection connection, String message) throws IOException {
        String body = readBody(connection, message);
        try { return DriveFile.from(new JSONObject(body)); }
        catch (Exception error) { throw new IOException("استجابة Google Drive غير صالحة", error); }
    }

    private static String readBody(HttpURLConnection connection, String message) throws IOException {
        int status = connection.getResponseCode();
        InputStream stream = status >= 200 && status < 300
                ? connection.getInputStream() : connection.getErrorStream();
        String body = stream == null ? "" : readText(stream);
        connection.disconnect();
        if (status < 200 || status >= 300) throw new IOException(message + " (HTTP " + status + "): " + body);
        return body;
    }

    private static InputStream checkedInput(HttpURLConnection connection, String message) throws IOException {
        int status = connection.getResponseCode();
        if (status < 200 || status >= 300) {
            String error = connection.getErrorStream() == null ? "" : readText(connection.getErrorStream());
            connection.disconnect();
            throw new IOException(message + " (HTTP " + status + "): " + error);
        }
        return connection.getInputStream();
    }

    private static String readText(InputStream input) throws IOException {
        StringBuilder result = new StringBuilder();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) result.append(new String(buffer, 0, count, StandardCharsets.UTF_8));
        input.close();
        return result.toString();
    }

    private static void copy(InputStream input, OutputStream output) throws IOException {
        byte[] buffer = new byte[BUFFER_SIZE];
        int count;
        while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
        output.flush();
    }

    private static void write(OutputStream output, String value) throws IOException {
        output.write(value.getBytes(StandardCharsets.UTF_8));
    }

    public static final class DriveFile {
        public final String id;
        public final String name;
        public final long size;
        public final String modifiedTime;

        private DriveFile(String id, String name, long size, String modifiedTime) {
            this.id = id; this.name = name; this.size = size; this.modifiedTime = modifiedTime;
        }

        static DriveFile from(JSONObject object) {
            return new DriveFile(
                    object.optString("id"),
                    object.optString("name"),
                    object.optLong("size", 0),
                    object.optString("modifiedTime")
            );
        }

        @Override public String toString() { return name + " (" + size + " bytes)"; }
    }
}
