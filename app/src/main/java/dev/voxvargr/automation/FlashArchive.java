package dev.voxvargr.automation;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import java.util.zip.*;

import javax.crypto.*;
import javax.crypto.spec.*;

/** Portable v1 container. Authentication and ALL content hashes precede any restore. */
final class FlashArchive {
    static final byte[] MAGIC = "VOXFLASH1\n".getBytes(StandardCharsets.US_ASCII);
    static final int ITERATIONS = 310_000;
    static final long RESERVE = 256L * 1024 * 1024;
    static final int MAX_ENTRIES = 200_000;
    static final int FRAME = 1024 * 1024;

    interface Progress {
        void update(String message) throws IOException;
    }

    private FlashArchive() {}

    static String path(String name) throws IOException {
        if (name == null
                || name.isEmpty()
                || name.length() > 1024
                || name.startsWith("/")
                || name.contains("\\")
                || name.matches(".*[\\p{Cntrl}:].*")) throw new IOException("Unsafe archive path");
        String[] parts = name.split("/", -1);
        if (parts.length > 64) throw new IOException("Archive path too deep");
        for (String part : parts)
            if (part.isEmpty() || part.equals(".") || part.equals(".."))
                throw new IOException("Unsafe archive path");
        return name;
    }

    static String hash(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[65536];
            int n;
            while ((n = in.read(buffer)) != -1) {
                cancelled();
                digest.update(buffer, 0, n);
            }
        }
        StringBuilder result = new StringBuilder();
        for (byte b : digest.digest()) result.append(String.format(Locale.ROOT, "%02x", b & 255));
        return result.toString();
    }

    static void cancelled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted())
            throw new InterruptedIOException(
                    "Operation cancelled; incomplete work was not committed");
    }

    static void space(File directory, long incoming) throws IOException {
        if (incoming < 0 || directory.getUsableSpace() - RESERVE < incoming)
            throw new IOException("Insufficient private staging space (256 MiB reserve required)");
    }

    static void copy(InputStream in, OutputStream out, long limit, File spaceAt)
            throws IOException {
        byte[] buffer = new byte[65536];
        long total = 0;
        int n;
        while ((n = in.read(buffer)) != -1) {
            cancelled();
            if (n > limit - total)
                throw new IOException("File exceeds declared size or import limit");
            if (spaceAt != null) space(spaceAt, n);
            out.write(buffer, 0, n);
            total += n;
        }
    }

    static void write(
            File destination,
            File payload,
            JSONObject manifest,
            char[] password,
            boolean compress,
            Progress progress)
            throws Exception {
        if (password.length < 12)
            throw new IOException("Use a backup password of at least 12 characters");
        List<File> files = new ArrayList<>();
        collect(payload, payload, files);
        JSONArray entries = new JSONArray();
        for (File file : files) {
            progress.update("Hashing " + file.getName());
            entries.put(
                    new JSONObject()
                            .put("path", relative(payload, file))
                            .put("size", file.length())
                            .put("sha256", hash(file)));
        }
        manifest.put("format", "dev.voxvargr.flash-a-holic")
                .put("version", 1)
                .put("entries", entries);
        byte[] metadata = manifest.toString(2).getBytes(StandardCharsets.UTF_8);
        if (metadata.length > 16 * 1024 * 1024) throw new IOException("Manifest too large");
        byte[] salt = new byte[16], nonce = new byte[12];
        SecureRandom random = new SecureRandom();
        random.nextBytes(salt);
        random.nextBytes(nonce);
        byte[] header = header(salt, nonce);
        byte[] key = key(password, salt);
        boolean complete = false;
        try (FileOutputStream file = new FileOutputStream(destination)) {
            file.write(header);
            try (ZipOutputStream zip = new ZipOutputStream(new Frames(file, key, nonce, header))) {
                zip.setLevel(compress ? 6 : 0);
                zip.putNextEntry(new ZipEntry("manifest.json"));
                zip.write(metadata);
                zip.closeEntry();
                for (File source : files) {
                    progress.update("Packing " + source.getName());
                    space(destination.getParentFile(), source.length() + 65536);
                    zip.putNextEntry(new ZipEntry(relative(payload, source)));
                    try (InputStream in = new FileInputStream(source)) {
                        copy(in, zip, source.length(), destination.getParentFile());
                    }
                    zip.closeEntry();
                }
                zip.finish();
            }
            complete = true;
        } finally {
            Arrays.fill(key, (byte) 0);
            if (!complete) Files.deleteIfExists(destination.toPath());
        }
    }

    /** Destination must be a NEW private directory. No destination data is touched on failure. */
    static JSONObject read(File source, File destination, char[] password, Progress progress)
            throws Exception {
        if (!destination.mkdir()) throw new IOException("Import staging must be a fresh directory");
        File plain = new File(destination, "authenticated.zip");
        boolean complete = false;
        try {
            byte[] salt = new byte[16], nonce = new byte[12];
            try (DataInputStream in =
                    new DataInputStream(new BufferedInputStream(new FileInputStream(source)))) {
                byte[] magic = new byte[MAGIC.length];
                in.readFully(magic);
                if (!Arrays.equals(magic, MAGIC) || in.readInt() != ITERATIONS)
                    throw new IOException("Unsupported backup format/KDF");
                in.readFully(salt);
                in.readFully(nonce);
                byte[] key = key(password, salt);
                try (OutputStream out = new BufferedOutputStream(new FileOutputStream(plain))) {
                    long sequence = 0;
                    while (true) {
                        cancelled();
                        int length = in.readInt();
                        if (length < 0 || length > FRAME)
                            throw new IOException("Invalid encrypted frame");
                        byte[] encrypted = new byte[length + 16];
                        in.readFully(encrypted);
                        byte[] decoded =
                                frame(
                                                Cipher.DECRYPT_MODE,
                                                key,
                                                nonce,
                                                header(salt, nonce),
                                                sequence++,
                                                length)
                                        .doFinal(encrypted);
                        if (length == 0) {
                            if (in.read() != -1) throw new IOException("Trailing backup data");
                            break;
                        }
                        space(destination, decoded.length);
                        out.write(decoded);
                    }
                } finally {
                    Arrays.fill(key, (byte) 0);
                }
            }
            progress.update("Authenticated; checking every backup entry");
            JSONObject manifest;
            try (ZipFile zip = new ZipFile(plain)) {
                ZipEntry info = zip.getEntry("manifest.json");
                if (info == null || info.getSize() < 1 || info.getSize() > 16 * 1024 * 1024)
                    throw new IOException("Missing or oversized manifest");
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                try (InputStream in = zip.getInputStream(info)) {
                    copy(in, bytes, 16 * 1024 * 1024, null);
                }
                manifest = new JSONObject(bytes.toString(StandardCharsets.UTF_8.name()));
                if (!"dev.voxvargr.flash-a-holic".equals(manifest.getString("format"))
                        || manifest.getInt("version") != 1)
                    throw new IOException("Unsupported manifest");
                manifest.getJSONObject("device");
                JSONArray components = manifest.getJSONArray("components");
                manifest.getJSONArray("failures");
                if (components.length() < 1 || components.length() > 10000)
                    throw new IOException("Invalid component count");
                Set<String> componentIds = new HashSet<>();
                for (int i = 0; i < components.length(); i++) {
                    JSONObject component = components.getJSONObject(i);
                    String id = component.getString("id");
                    if (!id.matches("c[0-9]{6}")
                            || !componentIds.add(id)
                            || !component.getString("path").equals("payload/" + id))
                        throw new IOException("Invalid component binding");
                    component.getString("kind");
                    component.getString("label");
                }
                JSONArray entries = manifest.getJSONArray("entries");
                if (entries.length() > MAX_ENTRIES)
                    throw new IOException("Too many archive entries");
                Map<String, JSONObject> expected = new HashMap<>();
                for (int i = 0; i < entries.length(); i++) {
                    JSONObject entry = entries.getJSONObject(i);
                    String name = path(entry.getString("path"));
                    if (!name.startsWith("payload/")
                            || entry.getLong("size") < 0
                            || !entry.getString("sha256").matches("[a-f0-9]{64}")
                            || expected.put(name, entry) != null)
                        throw new IOException("Invalid manifest entry");
                }
                Set<String> seen = new HashSet<>();
                Enumeration<? extends ZipEntry> contents = zip.entries();
                while (contents.hasMoreElements()) {
                    ZipEntry entry = contents.nextElement();
                    String name = path(entry.getName());
                    if (!seen.add(name)) throw new IOException("Duplicate ZIP entry");
                    if (name.equals("manifest.json")) continue;
                    JSONObject record = expected.remove(name);
                    if (record == null
                            || entry.isDirectory()
                            || entry.getSize() != record.getLong("size"))
                        throw new IOException("Unlisted or incorrectly sized entry");
                    progress.update("Verifying " + name);
                    File target = new File(destination, name);
                    mkdir(target.getParentFile());
                    space(destination, entry.getSize());
                    try (InputStream in = zip.getInputStream(entry);
                            OutputStream out = new FileOutputStream(target)) {
                        copy(in, out, entry.getSize(), destination);
                    }
                    if (target.length() != entry.getSize()
                            || !hash(target).equals(record.getString("sha256")))
                        throw new IOException("Backup checksum mismatch");
                }
                if (!expected.isEmpty()) throw new IOException("Backup entries missing");
            }
            byte[] authenticatedManifest = manifest.toString(2).getBytes(StandardCharsets.UTF_8);
            space(destination, authenticatedManifest.length);
            Files.write(new File(destination, "manifest.json").toPath(), authenticatedManifest);
            Files.delete(plain.toPath());
            complete = true;
            return manifest;
        } finally {
            if (!complete) remove(destination);
        }
    }

    static void mkdir(File file) throws IOException {
        if (!file.isDirectory() && !file.mkdirs())
            throw new IOException("Cannot create private backup directory");
    }

    static void remove(File file) throws IOException {
        if (Files.isSymbolicLink(file.toPath())) {
            Files.deleteIfExists(file.toPath());
            return;
        }
        File[] children = file.listFiles();
        if (children != null) for (File child : children) remove(child);
        Files.deleteIfExists(file.toPath());
    }

    private static void collect(File base, File current, List<File> files) throws IOException {
        if (Files.isSymbolicLink(current.toPath()))
            throw new IOException("Payload symlinks are forbidden");
        File[] children = current.listFiles();
        if (children == null) throw new IOException("Cannot enumerate payload");
        Arrays.sort(children, Comparator.comparing(File::getName));
        for (File file : children) {
            if (file.isDirectory()) collect(base, file, files);
            else if (file.isFile()) {
                path(relative(base, file));
                files.add(file);
            } else throw new IOException("Unsupported payload file");
            if (files.size() > MAX_ENTRIES) throw new IOException("Too many files");
        }
    }

    private static String relative(File base, File file) {
        return "payload/"
                + base.toPath()
                        .relativize(file.toPath())
                        .toString()
                        .replace(File.separatorChar, '/');
    }

    private static byte[] header(byte[] salt, byte[] nonce) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.write(MAGIC);
        out.writeInt(ITERATIONS);
        out.write(salt);
        out.write(nonce);
        return bytes.toByteArray();
    }

    private static byte[] key(char[] password, byte[] salt) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(password, salt, ITERATIONS, 256);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(spec)
                    .getEncoded();
        } finally {
            spec.clearPassword();
        }
    }

    private static Cipher frame(
            int mode, byte[] key, byte[] base, byte[] aad, long sequence, int length)
            throws Exception {
        byte[] nonce = base.clone();
        for (int i = 0; i < 8; i++) nonce[11 - i] ^= (byte) (sequence >>> (i * 8));
        Cipher result = Cipher.getInstance("AES/GCM/NoPadding");
        result.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        result.updateAAD(aad);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream fields = new DataOutputStream(bytes);
        fields.writeLong(sequence);
        fields.writeInt(length);
        result.updateAAD(bytes.toByteArray());
        return result;
    }

    private static final class Frames extends OutputStream {
        final DataOutputStream out;
        final byte[] key, nonce, aad, buffer = new byte[FRAME];
        int used;
        long sequence;

        Frames(OutputStream out, byte[] key, byte[] nonce, byte[] aad) {
            this.out = new DataOutputStream(out);
            this.key = key;
            this.nonce = nonce;
            this.aad = aad;
        }

        @Override
        public void write(int b) throws IOException {
            buffer[used++] = (byte) b;
            if (used == FRAME) emit();
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            while (length > 0) {
                int count = Math.min(FRAME - used, length);
                System.arraycopy(bytes, offset, buffer, used, count);
                used += count;
                offset += count;
                length -= count;
                if (used == FRAME) emit();
            }
        }

        void emit() throws IOException {
            try {
                cancelled();
                out.writeInt(used);
                out.write(
                        frame(Cipher.ENCRYPT_MODE, key, nonce, aad, sequence++, used)
                                .doFinal(buffer, 0, used));
                used = 0;
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException("Backup encryption failed", e);
            }
        }

        @Override
        public void close() throws IOException {
            if (used > 0) emit();
            emit();
            out.close();
        }
    }
}
