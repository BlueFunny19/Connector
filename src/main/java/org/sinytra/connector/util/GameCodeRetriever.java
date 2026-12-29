package org.sinytra.connector.util;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.classfile.ClassFile;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.fabricmc.api.EnvType;
import org.slf4j.Logger;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;

import org.sinytra.connector.transformer.TransformerEnvironment;

public class GameCodeRetriever {
    private static final String LAUNCHER_MANIFEST_URL = "https://launchermeta.mojang.com/mc/game/version_manifest_v2.json";
    static final String CLEAN_PATH_PROPERTY = "connector.clean.path";
    private static final String VERSIONS_LIST = "META-INF/versions.list";
    private static final String VERSIONS_DIRECTORY = "META-INF/versions/";
    private static final String CLIENT_CLASS = "net/minecraft/client/Minecraft.class";
    private static final String SERVER_CLASS = "net/minecraft/server/MinecraftServer.class";
    private static final String SHA1 = "SHA-1";
    private static final String SHA256 = "SHA-256";
    private static final Logger LOGGER = LogUtils.getLogger();

    public static Path getCleanMinecraftJar(String version, TransformerEnvironment environment) {
        try {
            String override = System.getProperty(CLEAN_PATH_PROPERTY);
            if (override != null) {
                return validateLocalPath(override, environment.getEnvType());
            }

            Dist dist = FMLEnvironment.getDist();
            String side = switch (dist) {
                case CLIENT -> "client";
                case DEDICATED_SERVER -> "server";
            };
            Path output = environment.createCachedJarPath("minecraft/minecraft-%s-%s".formatted(version, side));
            boolean useCache = "true".equals(System.getProperty("connector.cache.enabled", "true"));
            return getOrFetchCachedJar(version, dist, output, useCache,
                    stream -> fetchMojangJar(version, side, stream));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while retrieving clean Minecraft " + version, e);
        } catch (IOException | IllegalArgumentException e) {
            throw new IllegalStateException("Failed to retrieve clean Minecraft " + version + ": " + e.getMessage(), e);
        }
    }

    private static Path validateLocalPath(String value, EnvType side) throws IOException {
        if (value.isBlank()) {
            throw new IOException(CLEAN_PATH_PROPERTY + " is empty");
        }
        Path path;
        try {
            path = Path.of(value).toAbsolutePath();
        } catch (InvalidPathException e) {
            throw new IOException("Invalid path in " + CLEAN_PATH_PROPERTY + ": " + value, e);
        }
        String gameClass = switch (side) {
            case CLIENT -> CLIENT_CLASS;
            case SERVER -> SERVER_CLASS;
        };
        try {
            byte[] bytes = readOverrideClass(path, gameClass);
            String className = ClassFile.of().parse(bytes).thisClass().asInternalName();
            if (!gameClass.equals(className + ".class")) {
                throw new IOException("Class file declares " + className);
            }
        } catch (IOException | IllegalArgumentException | IndexOutOfBoundsException e) {
            throw new IOException("%s at %s is invalid for %s (expected %s): %s"
                    .formatted(CLEAN_PATH_PROPERTY, path, side, gameClass, e.getMessage()), e);
        }
        return path;
    }

    private static byte[] readOverrideClass(Path path, String gameClass) throws IOException {
        if (Files.isDirectory(path) && Files.isReadable(path)) {
            Path classFile = path.resolve(gameClass);
            if (!Files.isRegularFile(classFile)) {
                throw new IOException("Missing class file");
            }
            return Files.readAllBytes(classFile);
        }
        if (!Files.isRegularFile(path) || !Files.isReadable(path)) {
            throw new IOException("Not a readable JAR or classes directory");
        }
        try (ZipFile zip = new ZipFile(path.toFile())) {
            if (zip.getEntry(VERSIONS_LIST) != null) {
                throw new IOException("This is a server bundler; use the nested game JAR");
            }
            ZipEntry entry = zip.getEntry(gameClass);
            if (entry == null || entry.isDirectory()) {
                throw new IOException("Missing class entry");
            }
            try (InputStream input = zip.getInputStream(entry)) {
                byte[] bytes = input.readAllBytes();
                // ZipFile does not validate entry CRCs when reading.
                CRC32 crc = new CRC32();
                crc.update(bytes);
                if (crc.getValue() != entry.getCrc()) {
                    throw new IOException("Class entry checksum mismatch");
                }
                return bytes;
            }
        } catch (ZipException e) {
            throw new IOException("Not a valid JAR: " + e.getMessage(), e);
        }
    }

    static Path getOrFetchCachedJar(String version, Dist dist, Path output, boolean useCache, ArchiveFetcher fetcher)
            throws IOException, InterruptedException {
        boolean server = dist == Dist.DEDICATED_SERVER;
        String algorithm = server ? SHA256 : SHA1;
        Path checksum = output.resolveSibling(output.getFileName() + (server ? ".sha256" : ".sha1"));
        if (useCache && isCacheValid(output, checksum, algorithm)) {
            return output;
        }

        Files.createDirectories(output.toAbsolutePath().getParent());
        try (TemporaryFile stagedJar = TemporaryFile.createBeside(output)) {
            String hash = null;
            IOException recoveryFailure = null;
            if (useCache && server && Files.isRegularFile(output)) {
                // Older Connector versions cached the entire bundler at this path.
                try {
                    hash = extractServerJar(version, output, stagedJar.path());
                } catch (IOException e) {
                    LOGGER.debug("Cannot recover cached server bundler {}", output, e);
                    recoveryFailure = e;
                }
            }

            if (hash == null) {
                try {
                    if (server) {
                        try (TemporaryFile bundle = TemporaryFile.createBeside(output)) {
                            downloadVerified(bundle.path(), fetcher);
                            hash = extractServerJar(version, bundle.path(), stagedJar.path());
                        }
                    } else {
                        hash = downloadVerified(stagedJar.path(), fetcher);
                        requireGameClass(stagedJar.path(), CLIENT_CLASS);
                    }
                } catch (IOException | InterruptedException e) {
                    if (recoveryFailure != null) {
                        e.addSuppressed(recoveryFailure);
                    }
                    throw e;
                }
            }

            if (useCache) {
                try (TemporaryFile stagedChecksum = TemporaryFile.createBeside(checksum)) {
                    Files.writeString(stagedChecksum.path(), hash, StandardCharsets.US_ASCII);
                    replace(stagedJar.path(), output);
                    replace(stagedChecksum.path(), checksum);
                }
            } else {
                replace(stagedJar.path(), output);
            }
            return output;
        }
    }

    private static boolean isCacheValid(Path jar, Path checksum, String algorithm) {
        if (!Files.isRegularFile(jar) || !Files.isRegularFile(checksum)) {
            return false;
        }
        try {
            String expected = Files.readString(checksum, StandardCharsets.US_ASCII);
            int hashLength = algorithm.equals(SHA256) ? 64 : 40;
            if (isHexHash(expected, hashLength) && expected.equalsIgnoreCase(hashFile(jar, algorithm))) {
                return true;
            }
            LOGGER.debug("Invalid checksum for cached clean game JAR {}", jar);
        } catch (IOException e) {
            LOGGER.debug("Could not verify cached clean game JAR {}", jar, e);
        }
        return false;
    }

    private static String downloadVerified(Path path, ArchiveFetcher fetcher) throws IOException, InterruptedException {
        MessageDigest digest = newDigest(SHA1);
        String expected;
        try (OutputStream output = new DigestOutputStream(Files.newOutputStream(path), digest)) {
            expected = fetcher.fetch(output);
        }
        String actual = HexFormat.of().formatHex(digest.digest());
        requireHash(expected, actual, "Mojang download");
        return actual;
    }

    private static String extractServerJar(String version, Path bundle, Path destination) throws IOException {
        try (ZipFile zip = new ZipFile(bundle.toFile())) {
            ZipEntry list = zip.getEntry(VERSIONS_LIST);
            if (list == null || list.isDirectory()) {
                throw new IOException("Missing " + VERSIONS_LIST + " in server bundler " + bundle);
            }
            String[] selected = null;
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(zip.getInputStream(list), StandardCharsets.UTF_8))) {
                for (String line; (line = reader.readLine()) != null;) {
                    if (line.isBlank()) {
                        continue;
                    }
                    // Format: SHA-256, version id, and path relative to META-INF/versions/, separated by tabs.
                    String[] parts = line.split("\t", -1);
                    if (parts.length != 3 || parts[1].isBlank()) {
                        throw new IOException("Malformed " + VERSIONS_LIST + " in server bundler " + bundle);
                    }
                    if (version.equals(parts[1])) {
                        if (selected != null) {
                            throw new IOException("Duplicate Minecraft " + version + " entry in " + VERSIONS_LIST);
                        }
                        selected = parts;
                    }
                }
            }
            if (selected == null) {
                throw new IOException("Minecraft " + version + " is not listed in " + VERSIONS_LIST);
            }
            if (!isHexHash(selected[0], 64)) {
                throw new IOException("Invalid SHA-256 for Minecraft " + version + " in " + VERSIONS_LIST);
            }

            String relativePath = selected[2];
            for (String part : relativePath.split("/", -1)) {
                if (part.isBlank() || part.equals(".") || part.equals("..") || part.indexOf('\\') >= 0) {
                    throw new IOException("Invalid server JAR path in " + VERSIONS_LIST + ": " + relativePath);
                }
            }
            String nestedPath = VERSIONS_DIRECTORY + relativePath;
            ZipEntry nested = zip.getEntry(nestedPath);
            if (nested == null || nested.isDirectory()) {
                throw new IOException("Missing nested server JAR " + nestedPath + " in " + bundle);
            }

            MessageDigest digest = newDigest(SHA256);
            try (InputStream input = new DigestInputStream(zip.getInputStream(nested), digest);
                    OutputStream output = Files.newOutputStream(destination)) {
                input.transferTo(output);
            }
            String hash = HexFormat.of().formatHex(digest.digest());
            requireHash(selected[0], hash, nestedPath);
            requireGameClass(destination, SERVER_CLASS);
            return hash;
        } catch (ZipException e) {
            throw new IOException("Invalid server bundler " + bundle + ": " + e.getMessage(), e);
        }
    }

    private static void requireGameClass(Path archive, String gameClass) throws IOException {
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            ZipEntry entry = zip.getEntry(gameClass);
            if (entry == null || entry.isDirectory()) {
                throw new IOException("Clean game JAR " + archive + " does not contain " + gameClass);
            }
        } catch (ZipException e) {
            throw new IOException("Invalid clean game JAR " + archive + ": " + e.getMessage(), e);
        }
    }

    private static String hashFile(Path file, String algorithm) throws IOException {
        MessageDigest digest = newDigest(algorithm);
        try (InputStream input = Files.newInputStream(file)) {
            byte[] buffer = new byte[8192];
            for (int read; (read = input.read(buffer)) != -1;) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest newDigest(String algorithm) {
        try {
            return MessageDigest.getInstance(algorithm);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Required digest algorithm unavailable: " + algorithm, e);
        }
    }

    private static boolean isHexHash(String value, int length) {
        return value.length() == length && value.chars().allMatch(HexFormat::isHexDigit);
    }

    private static void requireHash(String expected, String actual, String source) throws IOException {
        if (!expected.equalsIgnoreCase(actual)) {
            throw new IOException("Checksum mismatch for " + source + ": expected " + expected + ", got " + actual);
        }
    }

    private static void replace(Path staged, Path destination) throws IOException {
        try {
            Files.move(staged, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(staged, destination, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static String fetchMojangJar(String version, String side, OutputStream output)
            throws IOException, InterruptedException {
        try (HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(30))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build()) {
            LOGGER.debug("Fetching Mojang Launcher manifest for Minecraft {}", version);
            JsonObject manifest = fetchRemoteJson(client, LAUNCHER_MANIFEST_URL);
            String versionUrl = findVersionUrl(manifest, version);
            JsonObject details = fetchRemoteJson(client, versionUrl);
            if (!(details.get("downloads") instanceof JsonObject downloads)
                    || !(downloads.get(side) instanceof JsonObject download)) {
                throw new IOException("Mojang has no " + side + " download for Minecraft " + version);
            }
            String sha1 = requiredString(download, "sha1");
            if (!isHexHash(sha1, 40)) {
                throw new IOException("Invalid Mojang download SHA-1 for Minecraft " + version + " " + side);
            }
            String url = requiredString(download, "url");
            LOGGER.debug("Fetching clean Minecraft {} {} archive", version, side);
            try (InputStream body = openDownload(client, url)) {
                body.transferTo(output);
            }
            return sha1;
        }
    }

    private static String findVersionUrl(JsonObject manifest, String version) throws IOException {
        JsonElement entries = manifest.get("versions");
        if (entries == null || !entries.isJsonArray()) {
            throw new IOException("Mojang launcher manifest has no versions list");
        }
        for (JsonElement entry : entries.getAsJsonArray()) {
            if (!(entry instanceof JsonObject artifact)) {
                throw new IOException("Invalid version entry in the Mojang launcher manifest");
            }
            if (version.equals(requiredString(artifact, "id"))) {
                return requiredString(artifact, "url");
            }
        }
        throw new IOException("Minecraft " + version + " is not listed in the Mojang launcher manifest");
    }

    private static String requiredString(JsonObject object, String key) throws IOException {
        JsonElement value = object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new IOException("Missing Mojang manifest string field '" + key + "'");
        }
        return value.getAsString();
    }

    private static JsonObject fetchRemoteJson(HttpClient client, String url) throws IOException, InterruptedException {
        try (InputStreamReader reader = new InputStreamReader(openDownload(client, url), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (JsonParseException | IllegalStateException e) {
            throw new IOException("Invalid Mojang manifest at " + url, e);
        }
    }

    private static InputStream openDownload(HttpClient client, String url) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMinutes(2)).build();
        HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() != 200) {
            try (InputStream ignored = response.body()) {
                throw new IOException("HTTP " + response.statusCode() + " fetching " + url);
            }
        }
        return response.body();
    }

    @FunctionalInterface
    interface ArchiveFetcher {
        // Writes the archive and returns the expected SHA-1 from its download manifest.
        String fetch(OutputStream output) throws IOException, InterruptedException;
    }

    private record TemporaryFile(Path path) implements AutoCloseable {
        static TemporaryFile createBeside(Path destination) throws IOException {
            Path directory = destination.toAbsolutePath().getParent();
            Path path = Files.createTempFile(directory, destination.getFileName() + ".", ".tmp");
            return new TemporaryFile(path);
        }

        @Override
        public void close() throws IOException {
            Files.deleteIfExists(this.path);
        }
    }
}
