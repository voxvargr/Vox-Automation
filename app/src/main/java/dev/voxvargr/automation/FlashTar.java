package dev.voxvargr.automation;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Deliberately small USTAR reader. Never pass imported archives to a root tar process. */
final class FlashTar {
    private FlashTar() {}

    static void extract(File archive, File directory) throws IOException {
        if (!directory.mkdir())
            throw new IOException("Extraction needs an unused private directory");
        Set<String> seen = new HashSet<>();
        long total = 0;
        int count = 0;
        boolean complete = false;
        try (InputStream in = new BufferedInputStream(new FileInputStream(archive))) {
            byte[] header = new byte[512];
            while (true) {
                read(in, header);
                boolean zero = true;
                for (byte b : header) if (b != 0) zero = false;
                if (zero) {
                    read(in, header);
                    for (byte b : header)
                        if (b != 0) throw new IOException("Invalid tar terminator");
                    int b;
                    while ((b = in.read()) != -1)
                        if (b != 0) throw new IOException("Trailing tar content");
                    complete = true;
                    return;
                }
                if (++count > FlashArchive.MAX_ENTRIES)
                    throw new IOException("Too many tar entries");
                long checksum = 0;
                for (int i = 0; i < 512; i++)
                    checksum += i >= 148 && i < 156 ? 32 : header[i] & 255;
                if (checksum != number(header, 148, 8))
                    throw new IOException("Invalid tar checksum");
                String name = text(header, 0, 100), prefix = text(header, 345, 155);
                if (!prefix.isEmpty()) name = prefix + "/" + name;
                while (name.startsWith("./")) name = name.substring(2);
                while (name.endsWith("/")) name = name.substring(0, name.length() - 1);
                long size = number(header, 124, 12), mode = number(header, 100, 8);
                int type = header[156];
                if ((name.equals(".") || name.isEmpty()) && type == '5' && size == 0) continue;
                FlashArchive.path(name);
                if (type != 0 && type != '0' && type != '5')
                    throw new IOException(
                            "Recovery snapshot contains links, special files or extended tar"
                                    + " metadata; automatic extraction refused");
                if (!seen.add(name)) throw new IOException("Duplicate tar entry");
                File output = new File(directory, name);
                if (!output.getCanonicalPath()
                        .startsWith(directory.getCanonicalPath() + File.separator))
                    throw new IOException("Tar path escaped staging");
                if (type == '5') {
                    if (size != 0 || output.isFile())
                        throw new IOException("Invalid tar directory");
                    FlashArchive.mkdir(output);
                    continue;
                }
                if (output.exists() || size < 0 || Long.MAX_VALUE - total < size)
                    throw new IOException("Invalid tar file");
                total += size;
                FlashArchive.space(directory, size);
                FlashArchive.mkdir(output.getParentFile());
                try (OutputStream out = new FileOutputStream(output)) {
                    byte[] buffer = new byte[65536];
                    long remaining = size;
                    while (remaining > 0) {
                        FlashArchive.cancelled();
                        int n = in.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                        if (n < 0) throw new EOFException();
                        FlashArchive.space(directory, n);
                        out.write(buffer, 0, n);
                        remaining -= n;
                    }
                }
                // Ignore source UID/GID/SELinux/suid. Destination ownership and restorecon are
                // applied later.
                if ((mode & 0100) != 0 && !output.setExecutable(true, true))
                    throw new IOException("Cannot retain owner execute permission");
                long padding = (512 - size % 512) % 512;
                while (padding-- > 0) if (in.read() < 0) throw new EOFException();
            }
        } finally {
            if (!complete) FlashArchive.remove(directory);
        }
    }

    private static void read(InputStream in, byte[] bytes) throws IOException {
        new DataInputStream(in).readFully(bytes);
        FlashArchive.cancelled();
    }

    private static String text(byte[] bytes, int offset, int length) throws IOException {
        int end = offset;
        while (end < offset + length && bytes[end] != 0) end++;
        String value = new String(bytes, offset, end - offset, StandardCharsets.UTF_8);
        if (value.contains("\ufffd")) throw new IOException("Invalid UTF-8 tar path");
        return value;
    }

    private static long number(byte[] bytes, int offset, int length) throws IOException {
        String value = text(bytes, offset, length).trim();
        if (!value.matches("[0-7]{1,12}")) throw new IOException("Unsupported tar numeric field");
        try {
            return Long.parseLong(value, 8);
        } catch (NumberFormatException e) {
            throw new IOException("Tar numeric overflow", e);
        }
    }
}
