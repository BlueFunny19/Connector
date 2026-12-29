package org.sinytra.connector.transformer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.slf4j.SLF4JServiceProvider;
import org.junit.jupiter.api.Test;

class DistributionTest {
    private static final String DISTRIBUTION = System.getProperty("connector.probe.distribution");
    private static final String LEGAL_DIRECTORY = "META-INF/licenses/third-party/";
    private static final String LICENSE = "META-INF/LICENSE";
    private static final String NOTICE = "META-INF/NOTICE";

    @Test
    void retainsOriginalAttributionsWithOverlappingNames() throws Exception {
        try (var probe = new JarFile(DISTRIBUTION)) {
            for (var dependency : new Class<?>[]{LoggerContext.class, LogManager.class, SLF4JServiceProvider.class}) {
                assertOriginal(probe, dependency, LICENSE);
                assertOriginal(probe, dependency, NOTICE);
            }
            var plexus = Class.forName("org.codehaus.plexus.util.StringUtils", false, getClass().getClassLoader());
            assertOriginal(probe, plexus, "licenses/thoughtworks.TXT");

            assertNull(probe.getJarEntry(LICENSE));
            assertNull(probe.getJarEntry(NOTICE));
            assertNull(probe.getJarEntry("licenses/thoughtworks.TXT"));
            assertNotNull(probe.getJarEntry("META-INF/licenses/Connector.txt"));
            assertNotNull(probe.getJarEntry("META-INF/licenses/Apache-2.0.txt"));
        }
    }

    @Test
    void includesSupplementalTermsOnlyInTheStandaloneProbe() throws IOException {
        try (var probe = new JarFile(DISTRIBUTION);
                var library = new JarFile(System.getProperty("connector.probe.library"))) {
            assertTerms(probe, "JOptSimple.txt", "5.0.4", "Permission is hereby granted", "WITHOUT WARRANTY");
            assertTerms(probe, "ASM.txt", "9.11", "Redistribution and use", "POSSIBILITY OF SUCH DAMAGE");
            assertTerms(probe, "JLine.txt", "3.20.0", "Redistribution and use", "POSSIBILITY OF SUCH DAMAGE");
            assertTerms(probe, "LWJGL.txt", "3.4.3", "Redistribution and use", "POSSIBILITY OF SUCH DAMAGE");
            assertTerms(probe, "TerminalConsoleAppender.txt", "Minecrell", "Permission is hereby granted");
            assertTerms(probe, "Forge.txt", "12.0.17", "Forge Development LLC", "LGPL-2.1",
                    "JarJarMetadata", "JarJarSelector", "at-parser", "bus:8.0.5", "mergetool", "Kyle Wood");
            assertTerms(probe, "Forge-Exceptions.txt", "Copyright 2019 cpw", "Permission is hereby granted");
            assertTerms(probe, "SRGUtils.txt", "net.neoforged:srgutils:1.0.10", "net.minecraftforge:srgutils:0.4.15");
            assertTerms(probe, "LGPL-2.1.txt", "Version 2.1", "END OF TERMS AND CONDITIONS");
            assertTerms(probe, "LGPL-3.0.txt", "GNU LESSER GENERAL PUBLIC LICENSE", "GNU GENERAL PUBLIC LICENSE",
                    "END OF TERMS AND CONDITIONS");
            assertTerms(probe, "NightConfig.txt", "night-config:core", "night-config:toml", "LGPL-3.0.txt");
            assertTerms(probe, "Mojang.txt", "Microsoft Corporation", "LegacyXMLLayout", "Apache Software Foundation");
            assertTerms(probe, "FabricLoader.txt", "FabricMC", "Google Inc.", "Apache-2.0.txt");
            assertTerms(probe, "JavaLibraries.txt", "fastutil", "gson", "typetools", "picocli", "Apache-2.0.txt");
            assertTerms(probe, "Library-LICENSE.txt", "CERN", "Permission to use, copy, modify, distribute");

            assertNotNull(library.getEntry("META-INF/licenses/Connector.txt"));
            assertFalse(library.stream().anyMatch(entry -> entry.getName().startsWith(LEGAL_DIRECTORY)));
        }
    }

    private static void assertTerms(JarFile probe, String file, String... fragments) throws IOException {
        String text = readText(probe, LEGAL_DIRECTORY + file).replaceAll("\\s+", " ");
        for (String fragment : fragments) {
            assertTrue(text.contains(fragment), () -> file + " is missing: " + fragment);
        }
    }

    @Test
    void keepsTheStandaloneEntryPointAndMergedServicesWithoutGameClasses() throws IOException {
        try (var probe = new JarFile(DISTRIBUTION)) {
            assertEquals("org.sinytra.connector.transformer.runner.cli.Main",
                    probe.getManifest().getMainAttributes().getValue("Main-Class"));
            var services = readText(probe, "META-INF/services/org.spongepowered.asm.service.IMixinService")
                    .lines().toList();
            assertTrue(services.contains("org.sinytra.connector.transformer.runner.runtime.MixinServiceProbe"));
            assertTrue(services.contains("org.spongepowered.asm.service.modlauncher.MixinServiceModLauncher"));
            assertTrue(readText(probe, "META-INF/services/org.slf4j.spi.SLF4JServiceProvider").lines()
                    .anyMatch("org.apache.logging.slf4j.SLF4JServiceProvider"::equals));

            var names = new HashSet<String>();
            var entries = probe.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                var name = entry.getName();
                assertTrue(names.add(name), () -> "Duplicate Probe entry: " + name);
                assertFalse(name.startsWith("net/minecraft/") || name.startsWith("net/neoforged/neoforge/"),
                        () -> "Unexpected game entry: " + name);
            }
        }
    }

    private static void assertOriginal(JarFile probe, Class<?> dependency, String path)
            throws IOException, URISyntaxException {
        var file = new File(dependency.getProtectionDomain().getCodeSource().getLocation().toURI());
        var suffix = "/" + file.getName() + "/" + path;
        var entries = probe.stream().map(JarEntry::getName)
                .filter(name -> name.startsWith(LEGAL_DIRECTORY) && name.endsWith(suffix))
                .toList();
        assertEquals(1, entries.size(), () -> "Expected one scoped entry for " + suffix + ", found " + entries);
        try (var original = new JarFile(file)) {
            assertArrayEquals(readBytes(original, path), readBytes(probe, entries.getFirst()), entries.getFirst());
        }
    }

    private static String readText(JarFile jar, String path) throws IOException {
        return new String(readBytes(jar, path), StandardCharsets.UTF_8);
    }

    private static byte[] readBytes(JarFile jar, String path) throws IOException {
        var entry = jar.getJarEntry(path);
        assertNotNull(entry, () -> jar.getName() + " does not contain " + path);
        try (var input = jar.getInputStream(entry)) {
            return input.readAllBytes();
        }
    }
}
