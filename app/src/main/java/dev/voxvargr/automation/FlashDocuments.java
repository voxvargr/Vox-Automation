package dev.voxvargr.automation;

import android.content.*;
import android.net.Uri;
import android.provider.DocumentsContract;

import java.io.*;
import java.security.MessageDigest;
import java.util.*;

final class FlashDocuments {
    static String hash(ContentResolver resolver, Uri uri) throws Exception {
        MessageDigest hash = MessageDigest.getInstance("SHA-256");
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null)
                throw new IOException("Document cannot be reopened for checksum verification");
            byte[] bytes = new byte[65536];
            int n;
            while ((n = in.read(bytes)) != -1) {
                FlashArchive.cancelled();
                hash.update(bytes, 0, n);
            }
        }
        StringBuilder result = new StringBuilder();
        for (byte b : hash.digest()) result.append(String.format(Locale.ROOT, "%02x", b & 255));
        return result.toString();
    }

    static void export(Context context, File source, Uri destination) throws Exception {
        export(context, source, destination, FlashArchive.hash(source));
    }

    static void export(Context context, File source, Uri destination, String expectedHash)
            throws Exception {
        try (InputStream in = new FileInputStream(source);
                OutputStream out =
                        context.getContentResolver().openOutputStream(destination, "wt")) {
            if (out == null) throw new IOException("Destination is not writable");
            FlashArchive.copy(in, out, source.length(), null);
        }
        if (!expectedHash.equals(hash(context.getContentResolver(), destination)))
            throw new IOException(
                    "Destination checksum mismatch; incomplete exported document retained for"
                            + " review");
    }

    static void directory(Context context, File source, Uri tree, FlashArchive.Progress progress)
            throws Exception {
        Uri parent =
                DocumentsContract.buildDocumentUriUsingTree(
                        tree, DocumentsContract.getTreeDocumentId(tree));
        Uri output =
                DocumentsContract.createDocument(
                        context.getContentResolver(),
                        parent,
                        DocumentsContract.Document.MIME_TYPE_DIR,
                        "Flash-a-holic-" + UUID.randomUUID());
        if (output == null) throw new IOException("Provider cannot create a recovery directory");
        children(context, source, output, progress);
    }

    private static void children(
            Context context, File source, Uri destination, FlashArchive.Progress progress)
            throws Exception {
        File[] files = source.listFiles();
        if (files == null) throw new IOException("Recovery source unavailable");
        for (File file : files) {
            FlashArchive.cancelled();
            if (java.nio.file.Files.isSymbolicLink(file.toPath()))
                throw new IOException("Recovery source contains a link");
            progress.update("Exporting " + file.getName());
            Uri output =
                    DocumentsContract.createDocument(
                            context.getContentResolver(),
                            destination,
                            file.isDirectory()
                                    ? DocumentsContract.Document.MIME_TYPE_DIR
                                    : "application/octet-stream",
                            file.getName());
            if (output == null) throw new IOException("Provider cannot create recovery content");
            if (file.isDirectory()) children(context, file, output, progress);
            else export(context, file, output);
        }
    }
}
