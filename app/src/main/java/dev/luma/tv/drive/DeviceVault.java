package dev.luma.tv.drive;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Device-local authenticated storage. A null value removes the named record. */
public final class DeviceVault {
    private static final String VAULT = "luma.connected-services.v1";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int IV_BYTES = 12;

    private DeviceVault() {}

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(VAULT, Context.MODE_PRIVATE);
    }

    private static synchronized SecretKey secretKey() throws GeneralSecurityException, IOException {
        KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
        keys.load(null);
        SecretKey existing = (SecretKey) keys.getKey(VAULT, null);
        if (existing != null) return existing;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(VAULT,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }

    public static String read(Context context, String key) throws IOException {
        String encoded = prefs(context).getString(key, null);
        if (encoded == null) return null;
        try {
            byte[] data = Base64.decode(encoded, Base64.NO_WRAP);
            if (data.length < IV_BYTES + 16) throw new GeneralSecurityException("Invalid sealed value");
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, secretKey(),
                    new GCMParameterSpec(128, data, 0, IV_BYTES));
            cipher.updateAAD(key.getBytes(StandardCharsets.UTF_8));
            return new String(cipher.doFinal(data, IV_BYTES, data.length - IV_BYTES), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IOException("电视无法解密已保存的连接，请重新设置。", e);
        }
    }

    public static void write(Context context, String key, String value) throws IOException {
        SharedPreferences.Editor change = prefs(context).edit();
        if (value == null) {
            change.remove(key);
        } else {
            try {
                Cipher cipher = Cipher.getInstance(TRANSFORMATION);
                cipher.init(Cipher.ENCRYPT_MODE, secretKey());
                cipher.updateAAD(key.getBytes(StandardCharsets.UTF_8));
                byte[] encrypted = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
                byte[] iv = cipher.getIV();
                if (iv.length != IV_BYTES) throw new GeneralSecurityException("Unexpected IV length");
                byte[] data = Arrays.copyOf(iv, iv.length + encrypted.length);
                System.arraycopy(encrypted, 0, data, iv.length, encrypted.length);
                change.putString(key, Base64.encodeToString(data, Base64.NO_WRAP));
            } catch (GeneralSecurityException e) {
                throw new IOException("电视无法安全保存连接。", e);
            }
        }
        if (!change.commit()) throw new IOException("电视未能保存连接设置。");
    }
}
