package org.sinytra.connector.locator.filter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.module.ModuleFinder;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import net.neoforged.fml.classloading.JarContentsModule;
import net.neoforged.fml.classloading.JarContentsModuleFinder;
import net.neoforged.fml.jarcontents.JarContents;
import net.neoforged.fml.jarmoduleinfo.JarModuleInfo;
import net.neoforged.fml.loading.moddiscovery.readers.JarModsDotTomlModFileReader;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.locating.IModFile.Type;
import net.neoforged.neoforgespi.locating.ModFileDiscoveryAttributes;

import org.sinytra.connector.locator.filter.SplitPackageMerger.SplitInputPath;

class SplitPackageMergerTest {
    @Test
    void sharesOnlyConflictingPackagesWithoutChangingModIdentity(@TempDir Path root) throws IOException {
        var first = input(root, "first", Type.MOD, "shared/A.class", "other/A.class", "nativepkg/A.class");
        var second = input(root, "second", Type.MOD, "shared/B.class", "other/B.class", "nativepkg/B.class",
                "unique/B.class");
        var library = input(root, "library", Type.LIBRARY, "shared/C.class");
        var gameLibrary = input(root, "nativegame", Type.GAMELIBRARY, "nativepkg/Existing.class");
        Path supplement = root.resolve("connector.native.package.supplement.jar");

        try (var nativeContents = JarContents.ofPath(gameLibrary.path())) {
            var result = SplitPackageMerger.merge(List.of(first, second, library),
                    List.of(nativeFile(nativeContents, gameLibrary.type())), ClassLoader.getPlatformClassLoader(),
                    supplement);
            assertFalse(result.hasPluginSupplement());

            try (var owner = JarContents.ofFilteredPaths(result.jars().getFirst().paths());
                    var donor = JarContents.ofFilteredPaths(result.jars().get(1).paths());
                    var plain = JarContents.ofFilteredPaths(result.jars().getLast().paths())) {
                assertEquals(first.path(), owner.getPrimaryPath());
                assertEquals("first", new String(owner.get("fabric.mod.json").readAllBytes(), StandardCharsets.UTF_8));
                assertTrue(owner.containsFile("shared/B.class"));
                assertTrue(owner.containsFile("other/B.class"));
                assertFalse(owner.containsFile("unique/B.class"));
                assertFalse(owner.containsFile("shared/C.class"));
                assertFalse(owner.containsFile("nativepkg/A.class"));
                assertFalse(owner.containsFile("nativepkg/B.class"));
                assertFalse(donor.containsFile("nativepkg/B.class"));
                assertFalse(donor.containsFile("shared/B.class"));
                assertTrue(donor.containsFile("unique/B.class"));
                assertTrue(plain.containsFile("shared/C.class"));
            }
        }
    }

    @Test
    void linksMissingClassesFromBothGameModulesWithNativePluginPrecedence(@TempDir Path root) throws Exception {
        var plugin = input(root, "nativelib", Type.LIBRARY, Map.of("p/Old.class", valueClass("p/Old", 0, 1, null)));
        var first = input(root, "first", Type.MOD, Map.of(
                "p/Old.class", valueClass("p/Old", 0, 100, null),
                "p/New.class", valueClass("p/New", Opcodes.ACC_PUBLIC, 10, "p/Old"),
                "first/Caller.class", valueClass("first/Caller", Opcodes.ACC_PUBLIC, 0, "p/New")));
        var second = input(root, "second", Type.MOD, Map.of(
                "p/New.class", valueClass("p/New", Opcodes.ACC_PUBLIC, 20, "p/Old"),
                "second/Caller.class", valueClass("second/Caller", Opcodes.ACC_PUBLIC, 0, "p/New")));
        Path supplement = root.resolve("connector.native.package.supplement.jar");
        ClassLoader parentLoader = ClassLoader.getPlatformClassLoader();

        try (var nativeContents = JarContents.ofPath(plugin.path())) {
            var existing = List.of(nativeFile(nativeContents, plugin.type()));
            var result = SplitPackageMerger.merge(List.of(first, second), existing, parentLoader, supplement);
            assertTrue(result.hasPluginSupplement());

            try (var pluginContents = JarContents.ofPath(supplement);
                    var firstContents = JarContents.ofFilteredPaths(result.jars().getFirst().paths());
                    var secondContents = JarContents.ofFilteredPaths(result.jars().getLast().paths());
                    var plugins = new URLClassLoader(
                            new URL[]{plugin.path().toUri().toURL(), supplement.toUri().toURL()}, parentLoader)) {
                assertTrue(pluginContents.containsFile("p/New.class"));
                assertFalse(pluginContents.containsFile("p/Old.class"));
                var modules = List.of(module(firstContents), module(secondContents));
                var parentLayer = ModuleLayer.boot();
                var configuration = parentLayer.configuration().resolve(new JarContentsModuleFinder(modules),
                        ModuleFinder.of(), List.of("first", "second"));
                var gameLayer = parentLayer.defineModulesWithOneLoader(configuration, plugins);

                for (String name : List.of("first", "second")) {
                    assertFalse(gameLayer.findModule(name).orElseThrow().getPackages().contains("p"));
                    Class<?> caller = gameLayer.findLoader(name).loadClass(name + ".Caller");
                    // New.value accesses the package-private native Old.value, so both need the plugin loader.
                    assertEquals(11, caller.getMethod("value").invoke(null));
                }
            }

            var duplicateOnly = input(root, "duplicate", Type.MOD, "p/Old.class");
            var refreshed = SplitPackageMerger.merge(List.of(duplicateOnly), existing, parentLoader, supplement);
            assertFalse(refreshed.hasPluginSupplement());
            assertFalse(Files.exists(supplement));
        }
    }

    private static IModFile nativeFile(JarContents contents, Type type) {
        return IModFile.create(contents, JarModsDotTomlModFileReader::manifestParser, type,
                ModFileDiscoveryAttributes.DEFAULT);
    }

    private static JarContentsModule module(JarContents contents) {
        return new JarContentsModule(contents, JarModuleInfo.from(contents).createDescriptor(contents));
    }

    private static byte[] valueClass(String name, int methodAccess, int value, String dependency) {
        var writer = new ClassWriter(0);
        writer.visit(Opcodes.V25, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, name, null, "java/lang/Object", null);
        var method = writer.visitMethod(methodAccess | Opcodes.ACC_STATIC, "value", "()I", null, null);
        method.visitCode();
        method.visitLdcInsn(value);
        if (dependency != null) {
            method.visitMethodInsn(Opcodes.INVOKESTATIC, dependency, "value", "()I", false);
            method.visitInsn(Opcodes.IADD);
        }
        method.visitInsn(Opcodes.IRETURN);
        method.visitMaxs(2, 0);
        method.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static SplitInputPath input(Path root, String name, Type type, String... paths) throws IOException {
        Map<String, byte[]> entries = new HashMap<>();
        for (String path : paths) {
            entries.put(path, new byte[0]);
        }
        return input(root, name, type, entries);
    }

    private static SplitInputPath input(Path root, String name, Type type, Map<String, byte[]> entries)
            throws IOException {
        Path file = root.resolve(name + ".jar");
        try (var out = new JarOutputStream(Files.newOutputStream(file))) {
            out.putNextEntry(new JarEntry("fabric.mod.json"));
            out.write(name.getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
            for (var entry : entries.entrySet()) {
                out.putNextEntry(new JarEntry(entry.getKey()));
                out.write(entry.getValue());
                out.closeEntry();
            }
        }
        return new SplitInputPath(file, type);
    }
}
