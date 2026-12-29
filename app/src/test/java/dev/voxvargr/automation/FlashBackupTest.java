package dev.voxvargr.automation;

import static org.junit.Assert.*;

import org.json.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

public class FlashBackupTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private final char[] password = "a long portable test password".toCharArray();

    private JSONObject device() throws Exception {
        return new JSONObject()
                .put("fingerprint", "rom/build/one")
                .put("device", "device-a")
                .put("sdk", 36)
                .put("abis", "arm64-v8a");
    }

    private JSONObject manifest() throws Exception {
        return new JSONObject()
                .put("device", device())
                .put(
                        "components",
                        new JSONArray()
                                .put(
                                        new JSONObject()
                                                .put("id", "c000000")
                                                .put("path", "payload/c000000")
                                                .put("kind", "files")
                                                .put("label", "Files")))
                .put("failures", new JSONArray());
    }

    private File archive(int bytes, boolean compress) throws Exception {
        File payload = temp.newFolder();
        File component = new File(payload, "c000000");
        assertTrue(component.mkdir());
        byte[] content = new byte[bytes];
        new Random(47).nextBytes(content);
        Files.write(new File(component, "binary").toPath(), content);
        File archive = new File(temp.getRoot(), UUID.randomUUID() + ".vfa");
        FlashArchive.write(archive, payload, manifest(), password, compress, p -> {});
        return archive;
    }

    @Test
    public void portableEncryptedRoundTrip() throws Exception {
        File archive = archive(5000, true), out = new File(temp.getRoot(), "out");
        JSONObject manifest = FlashArchive.read(archive, out, password, p -> {});
        assertEquals(1, manifest.getInt("version"));
        assertEquals(5000, new File(out, "payload/c000000/binary").length());
        assertFalse(new File(out, "authenticated.zip").exists());
    }

    @Test
    public void multiframeUncompressedRoundTrip() throws Exception {
        File archive = archive(FlashArchive.FRAME * 2 + 333, false);
        File out = new File(temp.getRoot(), "out");
        FlashArchive.read(archive, out, password, p -> {});
        assertEquals(
                FlashArchive.FRAME * 2 + 333, new File(out, "payload/c000000/binary").length());
    }

    @Test
    public void wrongPasswordNeverPublishesImportedContents() throws Exception {
        File file = archive(100, true), out = new File(temp.getRoot(), "out");
        try {
            FlashArchive.read(file, out, "incorrect secret".toCharArray(), p -> {});
            fail();
        } catch (Exception expected) {
            assertFalse(out.exists());
        }
    }

    @Test
    public void ciphertextCorruptionNeverPublishesImportedContents() throws Exception {
        File file = archive(1000, false);
        byte[] bytes = Files.readAllBytes(file.toPath());
        bytes[bytes.length - 30] ^= 4;
        Files.write(file.toPath(), bytes);
        File out = new File(temp.getRoot(), "out");
        try {
            FlashArchive.read(file, out, password, p -> {});
            fail();
        } catch (Exception expected) {
            assertFalse(out.exists());
        }
    }

    @Test
    public void truncatedBackupFailsWithoutImport() throws Exception {
        File file = archive(1000, true);
        try (RandomAccessFile data = new RandomAccessFile(file, "rw")) {
            data.setLength(data.length() - 16);
        }
        File out = new File(temp.getRoot(), "out");
        try {
            FlashArchive.read(file, out, password, p -> {});
            fail();
        } catch (Exception expected) {
            assertFalse(out.exists());
        }
    }

    @Test
    public void trailingDataRejected() throws Exception {
        File file = archive(10, true);
        try (FileOutputStream out = new FileOutputStream(file, true)) {
            out.write(7);
        }
        File target = new File(temp.getRoot(), "out");
        try {
            FlashArchive.read(file, target, password, p -> {});
            fail();
        } catch (Exception expected) {
            assertFalse(target.exists());
        }
    }

    @Test
    public void frameReorderingRejected() throws Exception {
        File file = archive(FlashArchive.FRAME * 2, false);
        byte[] bytes = Files.readAllBytes(file.toPath());
        int header = FlashArchive.MAGIC.length + 4 + 16 + 12, frame = 4 + FlashArchive.FRAME + 16;
        byte[] first = Arrays.copyOfRange(bytes, header, header + frame);
        System.arraycopy(bytes, header + frame, bytes, header, frame);
        System.arraycopy(first, 0, bytes, header + frame, frame);
        Files.write(file.toPath(), bytes);
        File target = new File(temp.getRoot(), "out");
        try {
            FlashArchive.read(file, target, password, p -> {});
            fail();
        } catch (Exception expected) {
            assertFalse(target.exists());
        }
    }

    @Test
    public void weakPasswordRefused() throws Exception {
        File payload = temp.newFolder(), dest = new File(temp.getRoot(), "backup");
        try {
            FlashArchive.write(dest, payload, manifest(), "short".toCharArray(), true, p -> {});
            fail();
        } catch (IOException expected) {
            assertFalse(dest.exists());
        }
    }

    @Test
    public void existingImportDirectoryNeverOverwritten() throws Exception {
        File file = archive(50, true), dest = temp.newFolder();
        Files.write(new File(dest, "keep").toPath(), new byte[] {9});
        try {
            FlashArchive.read(file, dest, password, p -> {});
            fail();
        } catch (IOException expected) {
            assertEquals(9, Files.readAllBytes(new File(dest, "keep").toPath())[0]);
        }
    }

    @Test
    public void cancelledPackingDoesNotPublishContainer() throws Exception {
        File payload = temp.newFolder(), dest = new File(temp.getRoot(), "backup");
        Files.write(new File(payload, "x").toPath(), new byte[5]);
        try {
            FlashArchive.write(
                    dest,
                    payload,
                    manifest(),
                    password,
                    true,
                    p -> {
                        throw new InterruptedIOException();
                    });
            fail();
        } catch (InterruptedIOException expected) {
            assertFalse(dest.exists());
        }
    }

    @Test
    public void traversalAndAbsolutePathsRejected() throws Exception {
        for (String path :
                Arrays.asList(
                        "../x", "a/../x", "/x", "a\\x", "a//x", "a/./x", "C:x", "x\u0000y", "x/")) {
            try {
                FlashArchive.path(path);
                fail(path);
            } catch (IOException expected) {
            }
        }
        assertEquals("payload/安全/data", FlashArchive.path("payload/安全/data"));
    }

    @Test
    public void packageAndModuleNamesCannotChooseShellPaths() throws Exception {
        assertEquals("org.vox.vad", FlashPolicy.packageName("org.vox.vad"));
        for (String name : Arrays.asList("x;id", "../x", "org.x'", "org.x\ny")) {
            try {
                FlashPolicy.packageName(name);
                fail();
            } catch (IOException expected) {
            }
        }
        try {
            FlashPolicy.moduleId("../bad");
            fail();
        } catch (IOException expected) {
        }
    }

    @Test
    public void sameRomPrivateDataRequiresManualAuthorization() throws Exception {
        JSONObject c =
                new JSONObject()
                        .put("kind", "app_data")
                        .put("part", "databases")
                        .put("package", "org.example.app");
        assertEquals(FlashPolicy.MANUAL, FlashPolicy.classification(c, device(), device()));
        assertTrue(FlashPolicy.canRestore(c, device(), device()));
    }

    @Test
    public void crossRomDataIsHeldForMigration() throws Exception {
        JSONObject c =
                new JSONObject()
                        .put("kind", "app_data")
                        .put("part", "databases")
                        .put("package", "org.example.app");
        JSONObject next = device().put("fingerprint", "new/rom");
        assertEquals(FlashPolicy.MIGRATE, FlashPolicy.classification(c, device(), next));
        assertFalse(FlashPolicy.canRestore(c, device(), next));
    }

    @Test
    public void keyBoundAndDeviceProtectedDataNeverAutomaticallyRestored() throws Exception {
        for (String part : Arrays.asList("no_backup", "device_protected")) {
            JSONObject c =
                    new JSONObject()
                            .put("kind", "app_data")
                            .put("part", part)
                            .put("package", "org.example.app");
            assertFalse(FlashPolicy.canRestore(c, device(), device()));
            assertEquals(FlashPolicy.DEVICE, FlashPolicy.classification(c, device(), device()));
        }
    }

    @Test
    public void ownVoxIdentityAndSystemDataNeverAutomaticallyRestored() throws Exception {
        for (JSONObject c :
                Arrays.asList(
                        new JSONObject()
                                .put("kind", "app_data")
                                .put("package", "dev.voxvargr.automation")
                                .put("part", "files"),
                        new JSONObject()
                                .put("kind", "app_data")
                                .put("systemApp", true)
                                .put("part", "databases"),
                        new JSONObject().put("kind", "system_snapshot"),
                        new JSONObject().put("kind", "module_snapshot"))) {
            assertFalse(FlashPolicy.canRestore(c, device(), device()));
        }
    }

    @Test
    public void portableSettingsMigrateAcrossFactoryResetAndRom() throws Exception {
        JSONObject c = new JSONObject().put("kind", "portable");
        assertTrue(FlashPolicy.canRestore(c, device(), device().put("fingerprint", "new")));
    }

    @Test
    public void moduleExactVersionIncludesVersionCode() throws Exception {
        JSONObject installed = module("1.0", "10");
        assertTrue(FlashModules.matches(installed, module("1.0", "10")));
        assertFalse(FlashModules.matches(installed, module("1.0", "11")));
        assertFalse(FlashModules.matches(installed, module("2.0", "20")));
    }

    @Test
    public void originalModuleZipMetadataRecognized() throws Exception {
        File zip =
                moduleZip(
                        "module.prop",
                        "id=sample\n"
                                + "name=Example\n"
                                + "version=1.0\n"
                                + "versionCode=10\n"
                                + "updateJson=https://example.test/update.json\n");
        assertEquals("sample", FlashModules.inspect(zip).getString("id"));
    }

    @Test
    public void wrappedModuleDirectoryIsNotOriginalInstaller() throws Exception {
        try {
            FlashModules.inspect(
                    moduleZip("sample/module.prop", "id=sample\nversion=1\nversionCode=1\n"));
            fail();
        } catch (IOException expected) {
        }
    }

    @Test
    public void zipTraversalRejected() throws Exception {
        File zip = moduleZip("../module.prop", "id=sample\nversion=1\nversionCode=1\n");
        try {
            FlashModules.inspect(zip);
            fail();
        } catch (IOException expected) {
        }
    }

    @Test
    public void tarRegularFileExtractedWithoutSourceOwnership() throws Exception {
        File tar = tar("./nested/file", '0', "hello"), out = new File(temp.getRoot(), "tarout");
        FlashTar.extract(tar, out);
        assertEquals(
                "hello",
                new String(
                        Files.readAllBytes(new File(out, "nested/file").toPath()),
                        StandardCharsets.UTF_8));
    }

    @Test
    public void tarPathTraversalLeavesNoExtractedFiles() throws Exception {
        rejectTar("../escape", '0');
        assertFalse(new File(temp.getRoot(), "escape").exists());
    }

    @Test
    public void tarLinksAndSpecialFilesNeverReachRootRestore() throws Exception {
        for (char type : new char[] {'1', '2', '3', '4', '6', 'L', 'x'}) rejectTar("file", type);
    }

    @Test
    public void tarChecksumMismatchRefused() throws Exception {
        File file = tar("file", '0', "hello");
        byte[] bytes = Files.readAllBytes(file.toPath());
        bytes[0] ^= 1;
        Files.write(file.toPath(), bytes);
        File out = new File(temp.getRoot(), "tarout");
        try {
            FlashTar.extract(file, out);
            fail();
        } catch (IOException expected) {
            assertFalse(out.exists());
        }
    }

    @Test
    public void tarTruncationRefusedAndCleaned() throws Exception {
        File file = tar("file", '0', "hello");
        try (RandomAccessFile data = new RandomAccessFile(file, "rw")) {
            data.setLength(514);
        }
        File out = new File(temp.getRoot(), "tarout");
        try {
            FlashTar.extract(file, out);
            fail();
        } catch (IOException expected) {
            assertFalse(out.exists());
        }
    }

    @Test
    public void tailscaleIdentityAndUnauditedEcosystemNeedMigrationAdapters() throws Exception {
        JSONObject identity =
                new JSONObject()
                        .put("kind", "app_data")
                        .put("part", "files")
                        .put("package", "com.tailscale.ipn");
        assertEquals(FlashPolicy.DEVICE, FlashPolicy.classification(identity, device(), device()));
        assertFalse(FlashPolicy.canRestore(identity, device(), device()));
        JSONObject unknown =
                new JSONObject()
                        .put("kind", "app_data")
                        .put("part", "databases")
                        .put("package", "org.phone.plus")
                        .put("requiresMigrationAdapter", true);
        assertEquals(FlashPolicy.MIGRATE, FlashPolicy.classification(unknown, device(), device()));
        assertFalse(FlashPolicy.canRestore(unknown, device(), device()));
    }

    @Test
    public void moduleReleaseSourcesArePublicGithubHttpsOnly() throws Exception {
        assertEquals(
                "VR-25/acc",
                FlashModuleDownload.repository(
                        "https://raw.githubusercontent.com/VR-25/acc/master/module.json"));
        for (String value :
                Arrays.asList(
                        "http://github.com/owner/repo",
                        "https://127.0.0.1/zip",
                        "https://github.com.evil.test/zip",
                        "https://user:secret@github.com/owner/repo",
                        "https://github.com:8443/owner/repo",
                        "file:///tmp/archive.zip")) {
            try {
                FlashModuleDownload.publicGithub(value);
                fail(value);
            } catch (IOException expected) {
            }
        }
    }

    @Test
    public void originalInstallerPayloadCrcMustMatch() throws Exception {
        File file = temp.newFile();
        byte[] payload = "unique module binary fixture payload".getBytes(StandardCharsets.UTF_8);
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(file))) {
            zip.putNextEntry(new ZipEntry("module.prop"));
            zip.write(
                    "id=sample\nname=Fixture\nversion=1.0\nversionCode=1\n"
                            .getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            ZipEntry entry = new ZipEntry("payload.bin");
            entry.setMethod(ZipEntry.STORED);
            entry.setSize(payload.length);
            CRC32 crc = new CRC32();
            crc.update(payload);
            entry.setCrc(crc.getValue());
            zip.putNextEntry(entry);
            zip.write(payload);
            zip.closeEntry();
        }
        FlashModules.verifyPayload(file);
        byte[] bytes = Files.readAllBytes(file.toPath());
        int offset = -1;
        outer:
        for (int i = 0; i <= bytes.length - payload.length; i++) {
            for (int j = 0; j < payload.length; j++) if (bytes[i + j] != payload[j]) continue outer;
            offset = i;
            break;
        }
        assertTrue(offset >= 0);
        bytes[offset] ^= 1;
        Files.write(file.toPath(), bytes);
        try {
            FlashModules.verifyPayload(file);
            fail("Corrupt installer payload accepted");
        } catch (IOException expected) {
        }
    }

    @Test
    public void releaseTagIsOnlyACandidateAndCannotSubstituteDifferentModuleVersions()
            throws Exception {
        JSONObject installed = module("v1.2.3 (build 7)", "7");
        assertTrue(FlashModuleDownload.candidateTag("v1.2.3", installed));
        assertFalse(FlashModuleDownload.candidateTag("v1.2.4", installed));
        assertFalse(FlashModules.matches(installed, module("v1.2.4", "8")));
    }

    private JSONObject module(String version, String code) throws Exception {
        return new JSONObject()
                .put("id", "sample")
                .put("version", version)
                .put("versionCode", code);
    }

    private File moduleZip(String name, String prop) throws Exception {
        File file = temp.newFile();
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(file))) {
            zip.putNextEntry(new ZipEntry(name));
            zip.write(prop.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return file;
    }

    private void rejectTar(String path, char type) throws Exception {
        File file = tar(path, type, "x"),
                out = new File(temp.getRoot(), UUID.randomUUID().toString());
        try {
            FlashTar.extract(file, out);
            fail();
        } catch (IOException expected) {
            assertFalse(out.exists());
        }
    }

    private File tar(String path, char type, String content) throws Exception {
        File file = temp.newFile();
        byte[] header = new byte[512];
        put(header, 0, 100, path);
        put(header, 100, 8, "0000600");
        put(header, 108, 8, "0000000");
        put(header, 116, 8, "0000000");
        put(
                header,
                124,
                12,
                String.format(
                        Locale.ROOT, "%011o", content.getBytes(StandardCharsets.UTF_8).length));
        put(header, 136, 12, "00000000000");
        Arrays.fill(header, 148, 156, (byte) ' ');
        header[156] = (byte) type;
        put(header, 257, 6, "ustar");
        long checksum = 0;
        for (byte b : header) checksum += b & 255;
        put(header, 148, 8, String.format(Locale.ROOT, "%06o\0 ", checksum));
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(header);
            out.write(content.getBytes(StandardCharsets.UTF_8));
            int padding = (512 - content.getBytes(StandardCharsets.UTF_8).length % 512) % 512;
            out.write(new byte[padding + 1024]);
        }
        return file;
    }

    private void put(byte[] target, int offset, int limit, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(bytes, 0, target, offset, Math.min(limit, bytes.length));
    }
}
