package org.sinytra.connector.transformer.jar;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.objectweb.asm.Opcodes.ACC_ABSTRACT;
import static org.objectweb.asm.Opcodes.ACC_PRIVATE;
import static org.objectweb.asm.Opcodes.ACC_PUBLIC;
import static org.objectweb.asm.Opcodes.RETURN;
import static org.objectweb.asm.Opcodes.V21;
import static org.sinytra.connector.transformer.runner.ProbeTestJars.writeJar;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import net.fabricmc.loader.impl.util.SystemProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Type;
import org.spongepowered.asm.launch.MixinBootstrap;

import net.neoforged.fml.jarcontents.JarContents;

import org.sinytra.connector.transformer.jar.JarTransformer.FabricModPath;
import org.sinytra.connector.transformer.jar.JarTransformer.TransformableJar;
import org.sinytra.connector.transformer.runner.PortableRuntimeEnvironment;

@Isolated("JarTransformer installs a global Mixin bytecode provider")
class TransformationCacheTest {
    private static final String TARGET = "cachefixture/Target";
    private static final String MIXIN = "cachefixture/RequiredMixin";

    @TempDir
    Path directory;
    private Path generated;
    private Path library;
    private List<TransformableJar> jars;

    @BeforeEach
    void prepare() throws IOException {
        generated = directory.resolve("adapter.jar");
        library = Files.writeString(directory.resolve("native.jar"), "native");
        jars = List.of(candidate("base"), candidate("derived"));
    }

    private TransformableJar candidate(String id) throws IOException {
        String json = "{\"schemaVersion\":1,\"id\":\"" + id + "\",\"version\":\"1\"}";
        Path input = writeJar(directory.resolve(id + ".jar"), Map.of("fabric.mod.json", json.getBytes(UTF_8)));
        var env = new PortableRuntimeEnvironment(directory, directory.resolve("report"), directory.resolve("clean.jar"),
                generated, "26.3");
        Path output = Files.writeString(directory.resolve(id + "-out.jar"), "original");
        return candidate(input, output, env);
    }

    private static TransformableJar candidate(Path input, Path output, PortableRuntimeEnvironment environment)
            throws IOException {
        try (var jar = JarContents.ofPath(input)) {
            var metadata = MetadataReader.readJarMetadata(jar, MetadataReader.readModMetadata(jar), environment);
            return new TransformableJar(input.toFile(), new FabricModPath(output, metadata));
        }
    }

    private TransformationCache cache() throws IOException {
        return new TransformationCache(generated, "version", jars, List.of(library));
    }

    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void reusesOutputsOnlyWithTheSameEnvironmentStrippingMode() throws IOException {
        String property = SystemProperties.DISABLE_ENVIRONMENT_STRIP;
        String previous = System.clearProperty(property);
        try {
            cache().save();
            System.setProperty(property, "false");
            assertTrue(cache().isCurrent());
            System.setProperty(property, "true");
            assertFalse(cache().isCurrent());
            cache().save();
            System.clearProperty(property);
            assertFalse(cache().isCurrent());
        } finally {
            restoreProperty(property, previous);
        }
    }

    @Test
    void repairsCorruptOutputsAndMissingOrNewCompanions() throws IOException {
        cache().save();
        assertTrue(cache().isCurrent());
        Files.writeString(generated, "adapter");
        assertFalse(cache().isCurrent());
        cache().save();
        assertTrue(cache().isCurrent());
        Files.writeString(generated, "damaged");
        assertFalse(cache().isCurrent());
        Files.delete(generated);
        assertFalse(cache().isCurrent());
        cache().save();
        Files.writeString(jars.getLast().modPath().path(), "tampered");
        assertFalse(cache().isCurrent());
        Files.delete(jars.getLast().modPath().path());
        assertFalse(cache().isCurrent());
    }

    @Test
    void changingAParentLibraryOrTheResolutionOrderInvalidatesConsumers() throws IOException {
        cache().save();
        assertFalse(new TransformationCache(generated, "other", jars, List.of(library)).isCurrent());
        assertFalse(new TransformationCache(generated, "version", jars.reversed(), List.of(library)).isCurrent());
        assertFalse(new TransformationCache(generated, "version", jars.subList(1, 2), List.of(library)).isCurrent());
        Files.writeString(library, "change");
        assertFalse(cache().isCurrent());
        cache().save();
        Files.writeString(jars.getFirst().input().toPath(), "new parent");
        assertFalse(cache().isCurrent());
    }

    @Test
    void rejectsBrokenMarkersAndInterruptedRewrites() throws IOException {
        cache().save();
        Files.write(directory.resolve("adapter.jar.input"), new byte[]{(byte) 0xff});
        assertFalse(cache().isCurrent());
        Files.writeString(generated, "adapter");
        cache().save();
        TransformationCache.invalidate(generated);
        assertFalse(Files.exists(generated));
        Files.writeString(generated, "adapter");
        assertFalse(cache().isCurrent());
    }

    @Test
    void failedRequiredMixinReplacesTheJarWithoutPublishingAnApprovedMarker() throws IOException {
        Path clean = writeJar(directory.resolve("clean.jar"), Map.of(TARGET + ".class", targetClass(true)));
        Path incompatible = writeJar(directory.resolve("incompatible.jar"),
                Map.of(TARGET + ".class", targetClass(false)));
        var environment = new PortableRuntimeEnvironment(directory, directory.resolve("audit.txt"), clean,
                generated, "26.3") {
            @Override
            public String getJarCacheVersion() {
                return "version";
            }
        };
        Path output = directory.resolve("converted.jar");
        Path marker = generated.resolveSibling(generated.getFileName() + ".input");
        var approved = candidate(mixinJar("approved"), output, environment);
        var rejected = candidate(mixinJar("rejected"), output, environment);
        MixinBootstrap.init();
        var transformer = new JarTransformer(environment);

        String cacheEnabled = System.setProperty("connector.cache.enabled", "true");
        try {
            var initial = transformer.transform(List.of(approved), List.of(clean)).getFirst();
            assertNotNull(initial.auditTrail());
            assertFalse(initial.hasFailingMixins());
            assertTrue(Files.isRegularFile(marker));
            assertEquals("approved", readPayload(output));
            assertNull(transformer.transform(List.of(approved), List.of(clean)).getFirst().auditTrail());

            var failure = transformer.transform(List.of(rejected), List.of(incompatible)).getFirst();
            assertTrue(failure.hasFailingMixins(), "Removing the target method must fail the required injection");
            assertEquals("rejected", readPayload(output));
            assertFalse(Files.exists(marker));

            var rebuilt = transformer.transform(List.of(approved), List.of(clean)).getFirst();
            assertNotNull(rebuilt.auditTrail(), "The old key must not accept the rejected run's bytes");
            assertFalse(rebuilt.hasFailingMixins());
            assertTrue(Files.isRegularFile(marker));
            assertEquals("approved", readPayload(output));
        } finally {
            restoreProperty("connector.cache.enabled", cacheEnabled);
        }
    }

    private static void restoreProperty(String property, String previous) {
        if (previous == null) {
            System.clearProperty(property);
        } else {
            System.setProperty(property, previous);
        }
    }

    private Path mixinJar(String payload) throws IOException {
        return writeJar(directory.resolve(payload + ".jar"), Map.of(
                "fabric.mod.json", """
                        {"schemaVersion":1,"id":"required_mixin","version":"1","mixins":["cache.mixins.json"]}
                        """.getBytes(UTF_8),
                "cache.mixins.json", """
                        {"required":true,"package":"cachefixture","mixins":["RequiredMixin"]}
                        """.getBytes(UTF_8),
                MIXIN + ".class", requiredMixinClass(),
                "payload.txt", payload.getBytes(UTF_8)));
    }

    private static String readPayload(Path output) throws IOException {
        try (var jar = JarContents.ofPath(output)) {
            return new String(jar.readFile("payload.txt"), UTF_8);
        }
    }

    private static byte[] targetClass(boolean hasTargetMethod) {
        var writer = new ClassWriter(0);
        writer.visit(V21, ACC_PUBLIC, TARGET, null, "java/lang/Object", null);
        if (hasTargetMethod) {
            returnFromVoidMethod(writer.visitMethod(ACC_PUBLIC, "run", "()V", null, null), 1);
        }
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static byte[] requiredMixinClass() {
        var writer = new ClassWriter(0);
        writer.visit(V21, ACC_PUBLIC | ACC_ABSTRACT, MIXIN, null, "java/lang/Object", null);
        var mixin = writer.visitAnnotation("Lorg/spongepowered/asm/mixin/Mixin;", false);
        var targets = mixin.visitArray("value");
        targets.visit(null, Type.getObjectType(TARGET));
        targets.visitEnd();
        mixin.visitEnd();

        var handler = writer.visitMethod(ACC_PRIVATE, "required",
                "(Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;)V", null, null);
        var inject = handler.visitAnnotation("Lorg/spongepowered/asm/mixin/injection/Inject;", true);
        var methods = inject.visitArray("method");
        methods.visit(null, "run()V");
        methods.visitEnd();
        var points = inject.visitArray("at");
        var at = points.visitAnnotation(null, "Lorg/spongepowered/asm/mixin/injection/At;");
        at.visit("value", "HEAD");
        at.visitEnd();
        points.visitEnd();
        inject.visit("require", 1);
        inject.visitEnd();
        returnFromVoidMethod(handler, 2);
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static void returnFromVoidMethod(MethodVisitor method, int locals) {
        method.visitCode();
        method.visitInsn(RETURN);
        method.visitMaxs(0, locals);
        method.visitEnd();
    }
}
