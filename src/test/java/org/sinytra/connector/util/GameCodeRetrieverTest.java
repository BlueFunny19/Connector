package org.sinytra.connector.util;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import net.fabricmc.api.EnvType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import net.neoforged.api.distmarker.Dist;

import org.sinytra.connector.locator.ConnectorTransformerEnvironment;
import org.sinytra.connector.transformer.TransformerEnvironment;

class GameCodeRetrieverTest {
    private static final String VERSION = "26.3";
    private static final String CLEAN_PATH_PROPERTY = "connector.clean.path";
    private static final String CLIENT_CLASS = "net/minecraft/client/Minecraft.class";
    private static final String SERVER_CLASS = "net/minecraft/server/MinecraftServer.class";
    private static final String VERSIONS_LIST = "META-INF/versions.list";
    private static final String NESTED_JAR = "archives/unusual-server-name.jar";
    private static final String NESTED_ENTRY = "META-INF/versions/" + NESTED_JAR;

    @TempDir
    Path directory;

    @Test
    void extractsOnlyTheRequestedServerVersionAndReusesItOffline() throws Exception {
        byte[] old = gameJar(SERVER_CLASS, "old");
        byte[] clean = gameJar(SERVER_CLASS, "current");
        byte[] bundle = zip(Map.of(
                VERSIONS_LIST, text(versionLine(old, "26.2", "old.jar") + versionLine(clean, VERSION, NESTED_JAR)),
                "META-INF/versions/old.jar", old,
                NESTED_ENTRY, clean));
        Path output = this.directory.resolve("minecraft/server.jar");

        assertArrayEquals(clean, Files.readAllBytes(retrieve(Dist.DEDICATED_SERVER, output, download(bundle))));
        assertArrayEquals(clean, Files.readAllBytes(retrieve(Dist.DEDICATED_SERVER, output, offline())));
    }

    @Test
    void recoversAnOlderCachedBundlerWithoutDownloading() throws Exception {
        byte[] clean = gameJar(SERVER_CLASS, "clean");
        Path output = Files.write(this.directory.resolve("server.jar"), bundle(clean, clean));

        assertArrayEquals(clean, Files.readAllBytes(retrieve(Dist.DEDICATED_SERVER, output, offline())));
        assertArrayEquals(clean, Files.readAllBytes(retrieve(Dist.DEDICATED_SERVER, output, offline())));
    }

    @Test
    void replacesADamagedCachedBundlerWithAVerifiedDownload() throws Exception {
        byte[] clean = gameJar(SERVER_CLASS, "clean");
        byte[] damaged = gameJar(SERVER_CLASS, "wrong");
        Path output = Files.write(this.directory.resolve("server.jar"), bundle(clean, damaged));

        byte[] freshBundle = bundle(clean, clean);
        assertArrayEquals(clean, Files.readAllBytes(retrieve(Dist.DEDICATED_SERVER, output, download(freshBundle))));
        assertArrayEquals(clean, Files.readAllBytes(retrieve(Dist.DEDICATED_SERVER, output, offline())));
    }

    @Test
    void reusesClientCacheOfflineAndRepairsCorruptionWithoutPublishingABadDownload() throws Exception {
        byte[] clean = gameJar(CLIENT_CLASS, "clean");
        byte[] damaged = gameJar(CLIENT_CLASS, "wrong");
        Path output = this.directory.resolve("client.jar");
        assertArrayEquals(clean, Files.readAllBytes(retrieve(Dist.CLIENT, output, download(clean))));
        assertArrayEquals(clean, Files.readAllBytes(retrieve(Dist.CLIENT, output, offline())));
        Set<String> filesBefore = fileNames();
        Files.write(output, damaged);

        IOException failure = assertThrows(IOException.class, () -> retrieve(Dist.CLIENT, output, stream -> {
            stream.write(damaged);
            return hash(clean, "SHA-1");
        }));
        assertTrue(failure.getMessage().contains("Checksum mismatch for Mojang download"), failure::getMessage);
        assertArrayEquals(damaged, Files.readAllBytes(output));
        assertEquals(filesBefore, fileNames());

        assertArrayEquals(clean, Files.readAllBytes(retrieve(Dist.CLIENT, output, download(clean))));
        assertEquals(filesBefore, fileNames());
    }

    @Test
    void disabledCacheRefreshesEvenWhenThePreviousJarIsValid() throws Exception {
        byte[] previous = gameJar(CLIENT_CLASS, "old");
        byte[] refreshed = gameJar(CLIENT_CLASS, "new");
        Path output = this.directory.resolve("client.jar");
        retrieve(Dist.CLIENT, output, download(previous));

        Path result = GameCodeRetriever.getOrFetchCachedJar(VERSION, Dist.CLIENT, output, false, download(refreshed));
        assertArrayEquals(refreshed, Files.readAllBytes(result));
    }

    @Test
    void reportsMissingVersionAndMalformedOrAmbiguousBundleMetadata() throws Exception {
        byte[] nested = gameJar(SERVER_CLASS, "clean");
        assertInvalidBundle(zip(Map.of(NESTED_ENTRY, nested)), "Missing " + VERSIONS_LIST);
        assertInvalidBundle(zip(Map.of(VERSIONS_LIST, text(""), NESTED_ENTRY, nested)), "Minecraft 26.3 is not listed");
        assertInvalidBundle(zip(Map.of(
                VERSIONS_LIST, text(versionLine(nested, "26.2", NESTED_JAR)), NESTED_ENTRY, nested)),
                "Minecraft 26.3 is not listed");
        assertInvalidBundle(zip(Map.of(VERSIONS_LIST, text("missing\tcolumns\n"))), "Malformed " + VERSIONS_LIST);
        assertInvalidBundle(zip(Map.of(VERSIONS_LIST, text("not-a-hash\t" + VERSION + "\t" + NESTED_JAR))),
                "Invalid SHA-256");
        String line = versionLine(nested, VERSION, NESTED_JAR);
        assertInvalidBundle(zip(Map.of(VERSIONS_LIST, text(line + line), NESTED_ENTRY, nested)),
                "Duplicate Minecraft 26.3");
        assertInvalidBundle(zip(Map.of(VERSIONS_LIST, text(versionLine(nested, VERSION, "../wrong.jar")))),
                "Invalid server JAR path");
    }

    @Test
    void refusesMissingOrDamagedNestedArchives() throws Exception {
        byte[] nested = gameJar(SERVER_CLASS, "clean");
        byte[] wrong = gameJar(SERVER_CLASS, "different");
        byte[] notAnArchive = text("unreadable game archive");
        assertInvalidBundle(zip(Map.of(VERSIONS_LIST, text(versionLine(nested, VERSION, NESTED_JAR)))),
                "Missing nested server JAR");
        assertInvalidBundle(bundle(nested, wrong), "Checksum mismatch for " + NESTED_ENTRY);
        assertInvalidBundle(bundle(notAnArchive, notAnArchive), "Invalid clean game JAR");
    }

    @Test
    void keepsTheExistingJarAndReportsBothFailuresWhenServerRecoveryFails() throws Exception {
        byte[] damaged = text("damaged server bundle");
        Path output = Files.write(this.directory.resolve("server.jar"), damaged);
        Set<String> filesBefore = fileNames();

        IOException failure = assertThrows(IOException.class, () -> retrieve(Dist.DEDICATED_SERVER, output, stream -> {
            stream.write(1);
            throw new IOException("download failed");
        }));

        assertEquals("download failed", failure.getMessage());
        assertTrue(failure.getSuppressed()[0].getMessage().contains("Invalid server bundler"));
        assertArrayEquals(damaged, Files.readAllBytes(output));
        assertEquals(filesBefore, fileNames());
    }

    @ParameterizedTest
    @EnumSource(EnvType.class)
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void validatesLocalArchivesAndClassesDirectoriesForTheLaunchSide(EnvType side) throws Exception {
        TransformerEnvironment environment = new ConnectorTransformerEnvironment(VERSION, null, List.of(), List.of()) {
            @Override
            public EnvType getEnvType() {
                return side;
            }
        };
        String gameClass = side == EnvType.CLIENT ? CLIENT_CLASS : SERVER_CLASS;
        String otherClass = side == EnvType.CLIENT ? SERVER_CLASS : CLIENT_CLASS;
        byte[] marker = classBytes(gameClass);
        Path archive = Files.write(this.directory.resolve("clean.jar"), zip(Map.of(gameClass, marker)));
        Path classes = this.directory.resolve("classes");
        writeClassEntry(classes, gameClass, marker);

        byte[] otherMarker = classBytes(otherClass);
        Path wrongSideArchive = Files.write(this.directory.resolve("wrong-side.jar"),
                zip(Map.of(otherClass, otherMarker)));
        Path wrongSideClasses = this.directory.resolve("wrong-side");
        writeClassEntry(wrongSideClasses, otherClass, otherMarker);
        Path nonGameArchive = Files.write(this.directory.resolve("non-game.jar"), zip(Map.of("data", text("data"))));
        Path emptyClasses = Files.createDirectory(this.directory.resolve("empty"));
        Path corruptArchive = Files.write(this.directory.resolve("corrupt.jar"), text("not a ZIP file"));
        Path corruptClassArchive = Files.write(this.directory.resolve("corrupt-class.jar"),
                zip(Map.of(gameClass, text("not a class file"))));
        Path corruptClasses = this.directory.resolve("corrupt-classes");
        writeClassEntry(corruptClasses, gameClass, text("not a class file"));
        byte[] nested = zip(Map.of(SERVER_CLASS, classBytes(SERVER_CLASS)));
        Path bundler = Files.write(this.directory.resolve("bundler.jar"), bundle(nested, nested));

        String previous = System.getProperty(CLEAN_PATH_PROPERTY);
        try {
            System.setProperty(CLEAN_PATH_PROPERTY, archive.toString());
            assertEquals(archive, GameCodeRetriever.getCleanMinecraftJar(VERSION, environment));
            System.setProperty(CLEAN_PATH_PROPERTY, classes.toString());
            assertEquals(classes, GameCodeRetriever.getCleanMinecraftJar(VERSION, environment));

            assertInvalidOverride(environment, wrongSideArchive, gameClass, "Missing class entry");
            assertInvalidOverride(environment, wrongSideClasses, gameClass, "Missing class file");
            assertInvalidOverride(environment, nonGameArchive, gameClass, "Missing class entry");
            assertInvalidOverride(environment, emptyClasses, gameClass, "Missing class file");
            assertInvalidOverride(environment, corruptArchive, gameClass, "Not a valid JAR");
            assertInvalidOverride(environment, corruptClassArchive, gameClass, null);
            assertInvalidOverride(environment, corruptClasses, gameClass, null);
            assertInvalidOverride(environment, bundler, gameClass, "use the nested game JAR");
            assertInvalidOverride(environment, this.directory.resolve("missing.jar"), gameClass, "Not a readable JAR");
        } finally {
            if (previous == null) {
                System.clearProperty(CLEAN_PATH_PROPERTY);
            } else {
                System.setProperty(CLEAN_PATH_PROPERTY, previous);
            }
        }
    }

    private static void assertInvalidOverride(TransformerEnvironment environment, Path path, String gameClass,
            String reason) {
        System.setProperty(CLEAN_PATH_PROPERTY, path.toString());
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> GameCodeRetriever.getCleanMinecraftJar(VERSION, environment));
        String message = failure.getMessage();
        assertTrue(message.contains(CLEAN_PATH_PROPERTY), failure::getMessage);
        assertTrue(message.contains(path.toAbsolutePath().toString()), failure::getMessage);
        assertTrue(message.contains(gameClass), failure::getMessage);
        if (reason != null) {
            assertTrue(message.contains(reason), failure::getMessage);
        }
    }

    private static byte[] classBytes(String entry) {
        ClassDesc name = ClassDesc.ofInternalName(entry.substring(0, entry.length() - ".class".length()));
        return ClassFile.of().build(name, builder -> builder.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_SUPER));
    }

    private static void writeClassEntry(Path directory, String entry, byte[] bytes) throws IOException {
        Path file = directory.resolve(entry);
        Files.createDirectories(file.getParent());
        Files.write(file, bytes);
    }

    private void assertInvalidBundle(byte[] bundle, String expectedMessage) throws IOException {
        Path output = this.directory.resolve("server.jar");
        IOException failure = assertThrows(IOException.class,
                () -> retrieve(Dist.DEDICATED_SERVER, output, download(bundle)));
        assertTrue(failure.getMessage().contains(expectedMessage), failure::getMessage);
        assertFalse(Files.exists(output));
        assertTrue(fileNames().isEmpty());
    }

    private Set<String> fileNames() throws IOException {
        try (var paths = Files.list(this.directory)) {
            return paths.map(path -> path.getFileName().toString()).collect(Collectors.toSet());
        }
    }

    private static Path retrieve(Dist dist, Path output, GameCodeRetriever.ArchiveFetcher fetcher)
            throws IOException, InterruptedException {
        return GameCodeRetriever.getOrFetchCachedJar(VERSION, dist, output, true, fetcher);
    }

    private static GameCodeRetriever.ArchiveFetcher download(byte[] bytes) {
        return stream -> {
            stream.write(bytes);
            return hash(bytes, "SHA-1");
        };
    }

    private static GameCodeRetriever.ArchiveFetcher offline() {
        return stream -> {
            throw new AssertionError("A valid cache must not download a clean JAR");
        };
    }

    private static byte[] bundle(byte[] expected, byte[] actual) throws IOException {
        return zip(Map.of(VERSIONS_LIST, text(versionLine(expected, VERSION, NESTED_JAR)), NESTED_ENTRY, actual));
    }

    private static String versionLine(byte[] nested, String version, String relativePath) {
        return hash(nested, "SHA-256") + '\t' + version + '\t' + relativePath + '\n';
    }

    private static byte[] gameJar(String gameClass, String content) throws IOException {
        return zip(Map.of(gameClass, text(content)));
    }

    private static byte[] text(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static String hash(byte[] bytes, String algorithm) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance(algorithm).digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    private static byte[] zip(Map<String, byte[]> entries) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.setLevel(Deflater.NO_COMPRESSION);
            for (var entry : new TreeMap<>(entries).entrySet()) {
                ZipEntry member = new ZipEntry(entry.getKey());
                member.setTimeLocal(LocalDateTime.of(2000, 1, 1, 0, 0));
                zip.putNextEntry(member);
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
}
