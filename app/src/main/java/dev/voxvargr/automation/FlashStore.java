package dev.voxvargr.automation;

import android.content.Context;
import android.util.AtomicFile;

import org.json.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

final class FlashStore {
    final File root, backups, staging;

    FlashStore(Context context) throws IOException {
        root = new File(context.getNoBackupFilesDir(), "flash-a-holic");
        backups = new File(root, "backups");
        staging = new File(root, "staging");
        FlashArchive.mkdir(backups);
        FlashArchive.mkdir(staging);
    }

    synchronized JSONObject read(String name) throws Exception {
        AtomicFile file = new AtomicFile(new File(root, name));
        if (!file.getBaseFile().exists()) return new JSONObject();
        byte[] bytes = file.readFully();
        if (bytes.length > 16 * 1024 * 1024) throw new IOException("Backup record too large");
        return new JSONObject(new String(bytes, StandardCharsets.UTF_8));
    }

    synchronized void write(String name, JSONObject value) throws Exception {
        AtomicFile file = new AtomicFile(new File(root, name));
        FileOutputStream out = null;
        try {
            out = file.startWrite();
            out.write(value.toString(2).getBytes(StandardCharsets.UTF_8));
            file.finishWrite(out);
        } catch (Exception e) {
            if (out != null) file.failWrite(out);
            throw e;
        }
    }

    List<File> history() {
        File[] files =
                backups.listFiles(f -> f.isFile() && f.getName().matches("[a-f0-9-]{36}\\.vfa"));
        List<File> result =
                new ArrayList<>(files == null ? Collections.emptyList() : Arrays.asList(files));
        result.sort(Comparator.comparingLong(File::lastModified).reversed());
        return result;
    }

    File backup(String name) throws IOException {
        if (name == null || !name.matches("[a-f0-9-]{36}\\.vfa"))
            throw new IOException("Invalid backup name");
        File file = new File(backups, name);
        if (!file.getCanonicalFile().getParentFile().equals(backups.getCanonicalFile())
                || !file.isFile()) throw new IOException("Backup unavailable");
        return file;
    }

    static void text(File file, String value) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(value.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
    }
}
