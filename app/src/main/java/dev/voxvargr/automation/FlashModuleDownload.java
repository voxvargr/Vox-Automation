package dev.voxvargr.automation;

import org.json.*;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

import javax.net.ssl.HttpsURLConnection;

/**
 * Retrieves unchanged original release assets, always checking installed ID AND exact versions. No
 * root-framework identity, release upgrade, downloaded command or installer execution.
 */
final class FlashModuleDownload {
    static final long MAX_ZIP = 512L * 1024 * 1024;
    static final Set<String> HOSTS =
            new HashSet<>(
                    Arrays.asList(
                            "github.com",
                            "api.github.com",
                            "raw.githubusercontent.com",
                            "objects.githubusercontent.com",
                            "release-assets.githubusercontent.com"));

    static final class Result {
        final File file;
        final JSONObject metadata;

        Result(File file, JSONObject metadata) {
            this.file = file;
            this.metadata = metadata;
        }
    }

    static URI publicGithub(String value) throws IOException {
        try {
            URI uri = new URI(value);
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || uri.getHost() == null
                    || !HOSTS.contains(uri.getHost().toLowerCase(Locale.ROOT))
                    || uri.getUserInfo() != null
                    || uri.getFragment() != null
                    || (uri.getPort() != -1 && uri.getPort() != 443)
                    || value.length() > 8192)
                throw new IOException(
                        "Module downloads support public HTTPS GitHub release sources only; use the"
                                + " original-ZIP picker for other sources");
            return uri;
        } catch (URISyntaxException error) {
            throw new IOException("Invalid module release URL", error);
        }
    }

    static String repository(String value) throws IOException {
        URI uri = publicGithub(value);
        String[] parts = uri.getPath().split("/");
        if (parts.length < 3
                || !Arrays.asList("github.com", "raw.githubusercontent.com")
                        .contains(uri.getHost().toLowerCase(Locale.ROOT)))
            throw new IOException("Module URL does not identify a GitHub repository");
        String owner = parts[1], repo = parts[2];
        if (!owner.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,99}")
                || !repo.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,99}"))
            throw new IOException("Invalid repository identity");
        return owner + "/" + repo;
    }

    static boolean candidateTag(String tag, JSONObject installed) {
        String version = installed.optString("version").trim(),
                shortVersion = version.split("\\s+", 2)[0];
        for (String candidate :
                Arrays.asList(version, shortVersion, installed.optString("versionCode")))
            if (tag.equals(candidate)
                    || tag.equals("v" + candidate)
                    || (candidate.startsWith("v") && tag.equals(candidate.substring(1))))
                return true;
        return false;
    }

    static Result find(JSONObject installed, File cache, FlashArchive.Progress progress)
            throws Exception {
        String update = installed.optString("updateJson");
        if (update.isEmpty())
            throw new IOException("No declared update URL; select the exact original ZIP manually");
        publicGithub(update);
        FlashArchive.mkdir(cache);
        List<String> failures = new ArrayList<>();
        try {
            JSONObject current = new JSONObject(new String(json(update), StandardCharsets.UTF_8));
            if (installed.optString("version").equals(current.optString("version"))
                    && installed
                            .optString("versionCode")
                            .equals(String.valueOf(current.opt("versionCode"))))
                return asset(
                        installed,
                        current.getString("zipUrl"),
                        current.optLong("size", -1),
                        current.isNull("sha256") ? "" : current.optString("sha256"),
                        cache,
                        progress);
        } catch (Exception unavailable) {
            FlashArchive.cancelled();
            failures.add("Declared update metadata did not yield a verified exact original");
        }
        String repo = repository(update);
        JSONArray releases =
                new JSONArray(
                        new String(
                                json(
                                        "https://api.github.com/repos/"
                                                + repo
                                                + "/releases?per_page=100"),
                                StandardCharsets.UTF_8));
        int inspected = 0;
        for (int i = 0; i < releases.length(); i++) {
            JSONObject release = releases.getJSONObject(i);
            if (release.optBoolean("draft")
                    || !candidateTag(release.optString("tag_name"), installed)) continue;
            JSONArray assets = release.optJSONArray("assets");
            if (assets == null) continue;
            for (int a = 0; a < assets.length(); a++) {
                JSONObject item = assets.getJSONObject(a);
                if (!item.optString("name").toLowerCase(Locale.ROOT).endsWith(".zip")) continue;
                if (++inspected > 12)
                    throw new IOException(
                            "Too many exact-release ZIP candidates; choose the original asset"
                                    + " manually");
                String digest = item.isNull("digest") ? "" : item.optString("digest");
                if (digest.startsWith("sha256:")) digest = digest.substring(7);
                else if (!digest.isEmpty()) continue;
                try {
                    return asset(
                            installed,
                            item.getString("browser_download_url"),
                            item.getLong("size"),
                            digest,
                            cache,
                            progress);
                } catch (Exception mismatch) {
                    FlashArchive.cancelled();
                    failures.add("Release ZIP did not pass exact metadata/size/hash verification");
                }
            }
        }
        throw new IOException(
                "No verified original ZIP for the exact installed ID/version/versionCode was found."
                    + " Newer versions were not substituted; retain the installed-files snapshot"
                    + " and choose an original ZIP manually");
    }

    private static Result asset(
            JSONObject installed,
            String url,
            long size,
            String expectedHash,
            File cache,
            FlashArchive.Progress progress)
            throws Exception {
        publicGithub(url);
        if (size > MAX_ZIP || size == 0)
            throw new IOException(
                    "Release asset size is unsupported; choose the original ZIP manually");
        if (!expectedHash.isEmpty() && !expectedHash.matches("[a-fA-F0-9]{64}"))
            throw new IOException("Invalid publisher asset checksum");
        File temporary = new File(cache, "download-" + UUID.randomUUID() + ".partial");
        try {
            progress.update("Downloading exact installed module ZIP; no installation");
            fetch(url, temporary, size > 0 ? size : MAX_ZIP);
            if (size > 0 && temporary.length() != size)
                throw new IOException("Release asset size mismatch");
            JSONObject metadata = FlashModules.inspect(temporary);
            if (!FlashModules.matches(installed, metadata))
                throw new IOException("Release ZIP ID or installed version differs");
            FlashModules.verifyPayload(temporary);
            String hash = FlashArchive.hash(temporary);
            if (!expectedHash.isEmpty() && !expectedHash.equalsIgnoreCase(hash))
                throw new IOException("Release asset checksum mismatch");
            File target = new File(cache, hash + ".zip");
            if (!target.exists()) Files.move(temporary.toPath(), target.toPath());
            else if (!FlashArchive.hash(target).equals(hash))
                throw new IOException("Cached original checksum mismatch");
            metadata.put("sourceUrl", url)
                    .put("sourceSha256", hash)
                    .put("publisherChecksum", !expectedHash.isEmpty())
                    .put("enabled", installed.optBoolean("enabled", true));
            return new Result(target, metadata);
        } finally {
            Files.deleteIfExists(temporary.toPath());
        }
    }

    private static byte[] json(String url) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        connection(
                url,
                2 * 1024 * 1024,
                (in, length) -> FlashArchive.copy(in, bytes, 2 * 1024 * 1024, null));
        return bytes.toByteArray();
    }

    private interface Body {
        void read(InputStream input, long length) throws Exception;
    }

    private static void fetch(String url, File destination, long limit) throws Exception {
        connection(
                url,
                Math.min(limit, MAX_ZIP),
                (in, length) -> {
                    if (length > 0) FlashArchive.space(destination.getParentFile(), length);
                    try (OutputStream out = new FileOutputStream(destination)) {
                        FlashArchive.copy(
                                in, out, Math.min(limit, MAX_ZIP), destination.getParentFile());
                    }
                });
    }

    private static void connection(String original, long limit, Body body) throws Exception {
        URI uri = publicGithub(original);
        for (int redirects = 0; redirects <= 5; redirects++) {
            FlashArchive.cancelled();
            HttpsURLConnection connection = (HttpsURLConnection) uri.toURL().openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(20000);
            connection.setUseCaches(false);
            connection.setRequestProperty("User-Agent", "Vox-Flash-a-holic/1");
            connection.setRequestProperty("Accept-Encoding", "identity");
            try {
                int status = connection.getResponseCode();
                if (Arrays.asList(301, 302, 303, 307, 308).contains(status)) {
                    String location = connection.getHeaderField("Location");
                    if (location == null)
                        throw new IOException("Release redirect has no destination");
                    uri = publicGithub(uri.resolve(location).toString());
                    continue;
                }
                if (status != 200)
                    throw new IOException(
                            "Public release source rejected the request (HTTP " + status + ")");
                long length = connection.getContentLengthLong();
                if (length > limit)
                    throw new IOException("Release response exceeds the download limit");
                String encoding = connection.getHeaderField("Content-Encoding");
                if (encoding != null && !encoding.equalsIgnoreCase("identity"))
                    throw new IOException("Unsupported release content encoding");
                try (InputStream in = connection.getInputStream()) {
                    body.read(in, length);
                }
                return;
            } finally {
                connection.disconnect();
            }
        }
        throw new IOException("Too many release redirects");
    }
}
