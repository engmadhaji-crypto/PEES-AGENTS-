package com.pees.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.security.KeyStore;
import java.security.SecureRandom;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Keeps the Realm 64-byte key encrypted by an Android Keystore AES key. */
public final class RealmKeyStore {
    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String WRAPPING_ALIAS = "PESS_Realm_Wrapping_Key";
    private static final String PREFS = "pess_secure_storage";
    private static final String WRAPPED = "realm_key_wrapped";
    private static final String IV = "realm_key_iv";

    private RealmKeyStore() { }

    public static byte[] getOrCreateRealmKey(Context context) throws Exception {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String wrapped = prefs.getString(WRAPPED, null);
        String ivText = prefs.getString(IV, null);
        if (wrapped != null && ivText != null) {
            return decrypt(
                    Base64.decode(wrapped, Base64.NO_WRAP),
                    Base64.decode(ivText, Base64.NO_WRAP)
            );
        }

        byte[] realmKey = new byte[64];
        new SecureRandom().nextBytes(realmKey);
        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(iv);

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateWrappingKey(), new GCMParameterSpec(128, iv));
        byte[] encrypted = cipher.doFinal(realmKey);

        boolean saved = prefs.edit()
                .putString(WRAPPED, Base64.encodeToString(encrypted, Base64.NO_WRAP))
                .putString(IV, Base64.encodeToString(iv, Base64.NO_WRAP))
                .commit();
        if (!saved) throw new IllegalStateException("تعذر حفظ مفتاح Realm المشفر");
        return realmKey;
    }

    private static byte[] decrypt(byte[] encrypted, byte[] iv) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateWrappingKey(), new GCMParameterSpec(128, iv));
        byte[] key = cipher.doFinal(encrypted);
        if (key.length != 64) throw new IllegalStateException("مفتاح Realm غير صالح");
        return key;
    }

    private static SecretKey getOrCreateWrappingKey() throws Exception {
        KeyStore store = KeyStore.getInstance(KEYSTORE);
        store.load(null);
        if (store.containsAlias(WRAPPING_ALIAS)) {
            KeyStore.SecretKeyEntry entry = (KeyStore.SecretKeyEntry) store.getEntry(WRAPPING_ALIAS, null);
            return entry.getSecretKey();
        }

        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
        generator.init(new KeyGenParameterSpec.Builder(
                WRAPPING_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT
        )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setUserAuthenticationRequired(false)
                .build());
        return generator.generateKey();
    }
}
