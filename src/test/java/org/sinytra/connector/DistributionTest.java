package org.sinytra.connector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.jar.JarFile;
import java.util.jar.JarInputStream;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

class DistributionTest {
    private static final String DISTRIBUTION = System.getProperty("connector.distribution");
    private static final String MOD_CLASS = "org/sinytra/connector/mod/ConnectorMod.class";
    private static final String MIXINS = "connector.mixins.json";

    @Test
    void earlyServicesStayOutsideTheGameModule() throws IOException {
        try (var jar = new JarFile(DISTRIBUTION)) {
            assertNull(jar.getEntry(MOD_CLASS));
            assertNull(jar.getEntry(MIXINS));
            assertNotNull(jar.getEntry("net/neoforged/art/api/Transformer.class"));
            assertNotNull(jar.getEntry("org/sinytra/adapter/api/MethodPatch.class"));
            assertNull(jar.getEntry("org/sinytra/launchpad/api/Launchpad.class"));
            assertNull(jar.getEntry("net/fabricmc/loader/api/FabricLoader.class"));

            for (String service : List.of(
                    "net.neoforged.neoforgespi.language.IModLanguageLoader",
                    "net.neoforged.neoforgespi.locating.IModFileReader",
                    "net.neoforged.neoforgespi.transformation.ClassProcessor",
                    "net.neoforged.neoforgespi.locating.IDependencyLocator",
                    "net.neoforged.neoforgespi.locating.IModFileCandidateLocator",
                    "org.sinytra.connector.transformer.api.TransformerPlugin")) {
                String path = "META-INF/services/" + service;
                var entry = jar.getJarEntry(path);
                assertNotNull(entry, path);

                try (var input = jar.getInputStream(entry)) {
                    List<String> providers = new String(input.readAllBytes(), StandardCharsets.UTF_8).lines()
                            .map(line -> line.split("#", 2)[0].trim()).filter(line -> !line.isEmpty()).toList();
                    assertFalse(providers.isEmpty(), path);
                    for (String provider : providers) {
                        assertNotNull(jar.getEntry(classFile(provider)), provider);
                    }
                }
            }
        }
    }

    @Test
    void gameModuleContainsEveryConfiguredMixin() throws IOException {
        try (var jar = new JarFile(DISTRIBUTION)) {
            String modPath = findGameModule(jar);
            Set<String> entries = new HashSet<>();
            JsonObject config = null;
            try (var mod = new JarInputStream(jar.getInputStream(jar.getEntry(modPath)))) {
                for (var entry = mod.getNextJarEntry(); entry != null; entry = mod.getNextJarEntry()) {
                    entries.add(entry.getName());
                    if (entry.getName().equals(MIXINS)) {
                        config = JsonParser.parseReader(new InputStreamReader(mod, StandardCharsets.UTF_8))
                                .getAsJsonObject();
                    }
                }
            }

            assertTrue(entries.contains(MOD_CLASS));
            assertTrue(entries.contains("META-INF/neoforge.mods.toml"));
            assertNotNull(config, MIXINS);
            if (config.has("plugin")) {
                assertTrue(entries.contains(classFile(config.get("plugin").getAsString())));
            }
            String prefix = config.get("package").getAsString() + ".";
            Set<String> declared = new HashSet<>();
            for (String side : List.of("mixins", "client", "server")) {
                if (!config.has(side)) {
                    continue;
                }
                for (var mixin : config.getAsJsonArray(side)) {
                    String name = prefix + mixin.getAsString();
                    assertTrue(declared.add(name), "Duplicate mixin " + name);
                    assertTrue(entries.contains(classFile(name)), name);
                }
            }
            assertFalse(declared.isEmpty());
        }
    }

    private static String findGameModule(JarFile jar) throws IOException {
        var metadata = readJson(jar, "META-INF/jarjar/metadata.json");
        var paths = new HashMap<String, String>();
        for (var element : metadata.getAsJsonArray("jars")) {
            var dependency = element.getAsJsonObject();
            var id = dependency.getAsJsonObject("identifier");
            String coordinate = id.get("group").getAsString() + ":" + id.get("artifact").getAsString();
            String path = dependency.get("path").getAsString();

            assertNotNull(jar.getEntry(path), path);
            assertNull(paths.put(coordinate, path), "Duplicate embedded dependency " + coordinate);
        }

        assertEquals(Set.of("org.sinytra:connector-mod"), paths.keySet());
        return paths.get("org.sinytra:connector-mod");
    }

    private static JsonObject readJson(JarFile jar, String path) throws IOException {
        var entry = jar.getEntry(path);
        assertNotNull(entry, path);
        try (var reader = new InputStreamReader(jar.getInputStream(entry), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        }
    }

    private static String classFile(String name) {
        return name.replace('.', '/') + ".class";
    }
}
