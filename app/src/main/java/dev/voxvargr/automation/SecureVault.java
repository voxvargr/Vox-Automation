package dev.voxvargr.automation;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Private, no-backup AES-GCM records. A missing established key requires user recovery. */
final class SecureVault {
    private static final String ALIAS = "vox_private_state_v1";
    private static final byte[] AAD = "dev.voxvargr.automation.private.v1"
            .getBytes(StandardCharsets.UTF_8);
    private static final Object KEY_LOCK = new Object();
    private final File directory;
    private volatile SecretKey cachedKey;

    SecureVault(Context context) {
        directory = new File(context.getApplicationContext().getNoBackupFilesDir(), "secure");
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IllegalStateException("Private storage is unavailable");
        }
    }

    private SecretKey key() throws Exception {
        SecretKey existingKey=cachedKey;
        if(existingKey!=null)return existingKey;
        synchronized (KEY_LOCK) {
            if(cachedKey!=null)return cachedKey;
            KeyStore store = KeyStore.getInstance("AndroidKeyStore");
            store.load(null);
            File established = new File(directory, "key-established");
            if (!store.containsAlias(ALIAS)) {
                if (established.exists()) {
                    throw new IllegalStateException("Private key unavailable; explicit recovery required");
                }
                KeyGenerator generator = KeyGenerator.getInstance(
                        KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
                generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setRandomizedEncryptionRequired(true)
                        .build());
                generator.generateKey();
            }
            if (!established.exists()) {
                AtomicFile marker = new AtomicFile(established);
                FileOutputStream output = null;
                try {
                    output = marker.startWrite();
                    output.write(1);
                    marker.finishWrite(output);
                } catch (Exception failure) {
                    if (output != null) marker.failWrite(output);
                    throw failure;
                }
            }
            cachedKey=(SecretKey) store.getKey(ALIAS, null);
            return cachedKey;
        }
    }

    byte[] seal(byte[] plaintext) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        cipher.updateAAD(AAD);
        byte[] iv = cipher.getIV();
        byte[] encrypted = cipher.doFinal(plaintext);
        byte[] result = new byte[2 + iv.length + encrypted.length];
        result[0] = 1;
        result[1] = (byte) iv.length;
        System.arraycopy(iv, 0, result, 2, iv.length);
        System.arraycopy(encrypted, 0, result, 2 + iv.length, encrypted.length);
        return result;
    }

    byte[] open(byte[] record) throws Exception {
        if (record == null || record.length < 30 || record[0] != 1 || record[1] != 12) {
            throw new IllegalArgumentException("Invalid private record");
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, record, 2, 12));
        cipher.updateAAD(AAD);
        return cipher.doFinal(record, 14, record.length - 14);
    }

    synchronized byte[] read(String name) throws Exception {
        AtomicFile record = new AtomicFile(file(name));
        if (!record.getBaseFile().exists()) return null;
        try (FileInputStream input = record.openRead();
             ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (bytes.size() + count > 16 * 1024 * 1024) {
                    throw new IllegalArgumentException("Private record exceeds limit");
                }
                bytes.write(buffer, 0, count);
            }
            return open(bytes.toByteArray());
        }
    }

    synchronized void write(String name, byte[] value) throws Exception {
        byte[] encrypted = seal(value);
        AtomicFile record = new AtomicFile(file(name));
        FileOutputStream output = null;
        try {
            output = record.startWrite();
            output.write(encrypted);
            record.finishWrite(output);
        } catch (Exception failure) {
            if (output != null) record.failWrite(output);
            throw failure;
        }
    }

    synchronized void delete(String name) {
        new AtomicFile(file(name)).delete();
    }

    private File file(String name) {
        if (name == null || !name.matches("[A-Za-z0-9_.-]{1,100}")
                || "key-established".equals(name)) {
            throw new IllegalArgumentException("Invalid private record name");
        }
        return new File(directory, name);
    }
}
