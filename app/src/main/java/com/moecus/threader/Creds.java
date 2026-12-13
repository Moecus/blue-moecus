package com.moecus.threader;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * The account name and app password, kept in the app's private settings. The password is
 * encrypted with a key that lives in the phone's Android Keystore and never leaves it, so a
 * copy of the settings file alone does not reveal it. Backups skip the settings entirely
 * (res/xml/backup_rules.xml, data_extraction_rules.xml).
 */
final class Creds {
    private static final String PREFS = "account", KEY = "threader-password";

    private Creds() {}

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static String handle(Context c) {
        return prefs(c).getString("handle", "");
    }

    static void save(Context c, String handle, String password) throws Exception {
        prefs(c).edit()
                .clear() // a new sign-in: the old session goes
                .putString("handle", handle)
                .putString("password", encrypt(password))
                .apply();
    }

    /** The saved password, or null (none saved, or the key is gone: then sign in again). */
    static String password(Context c) {
        SharedPreferences p = prefs(c);
        String stored = p.getString("password", null), iv = p.getString("iv", null);
        // Builds before 109 kept the IV apart.
        if (stored != null && iv != null && stored.indexOf(':') < 0) return decrypt(iv + ":" + stored);
        return decrypt(stored);
    }

    /** The last session (JSON), kept like the password: posting from the queue reuses it. */
    static String session(Context c) {
        return decrypt(prefs(c).getString("session", null));
    }

    static void saveSession(Context c, String json) {
        try {
            prefs(c).edit().putString("session", encrypt(json)).apply();
        } catch (Exception e) {
            // not kept: the next post signs in again
        }
    }

    private static String encrypt(String text) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        byte[] secret = cipher.doFinal(text.getBytes(StandardCharsets.UTF_8));
        return Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP) + ":" + Base64.encodeToString(secret, Base64.NO_WRAP);
    }

    private static String decrypt(String stored) {
        if (stored == null) return null;
        int colon = stored.indexOf(':');
        if (colon < 0) return null;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Base64.decode(stored.substring(0, colon), Base64.NO_WRAP)));
            return new String(cipher.doFinal(Base64.decode(stored.substring(colon + 1), Base64.NO_WRAP)), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    static void forget(Context c) {
        prefs(c).edit().clear().apply();
    }

    private static SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(KEY)) return ((KeyStore.SecretKeyEntry) ks.getEntry(KEY, null)).getSecretKey();
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return g.generateKey();
    }
}
