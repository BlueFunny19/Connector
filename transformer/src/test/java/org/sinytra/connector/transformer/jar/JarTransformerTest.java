package org.sinytra.connector.transformer.jar;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.sinytra.connector.transformer.runner.ProbeTestJars.writeJar;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import org.spongepowered.asm.launch.MixinBootstrap;
import org.spongepowered.asm.service.MixinService;

import net.neoforged.fml.jarcontents.JarContents;

import org.sinytra.connector.transformer.jar.JarTransformer.TransformableJar;
import org.sinytra.connector.transformer.runner.PortableRuntimeEnvironment;
import org.sinytra.connector.transformer.runner.runtime.MixinServiceProbe;

@Isolated
class JarTransformerTest {
    @Test
    void preservesTheInstalledProviderOnCacheHitsAndEmptyBatches(@TempDir Path directory) throws IOException {
        String cacheEnabled = System.setProperty("connector.cache.enabled", "true");
        try {
            var service = probeService();
            var environment = environment(directory, "provider-scope");
            var transformer = new JarTransformer(environment);
            var jars = List.of(candidate(directory, environment, transformer));
            var transformed = transformer.transform(jars, List.of()).getFirst();
            assertNotNull(transformed.auditTrail());

            service.setLoader(name -> {
                throw new ClassNotFoundException(name);
            });
            var previous = service.getBytecodeProvider();
            try {
                var cached = transformer.transform(jars, List.of()).getFirst();
                assertNull(cached.auditTrail());
                assertEquals(transformed.output().path(), cached.output().path());
                assertSame(previous, service.getBytecodeProvider());

                assertTrue(transformer.transform(List.of(), List.of()).isEmpty());
                assertSame(previous, service.getBytecodeProvider());
            } finally {
                service.setLoader(null);
            }
        } finally {
            if (cacheEnabled == null) {
                System.clearProperty("connector.cache.enabled");
            } else {
                System.setProperty("connector.cache.enabled", cacheEnabled);
            }
        }
    }

    @Test
    void releasesTheTemporaryProviderAfterAJarWorkerFails(@TempDir Path directory) throws IOException {
        var service = probeService();
        var environment = environment(directory, null);
        var transformer = new JarTransformer(environment);
        var candidate = candidate(directory, environment, transformer);
        // The file remains a readable JAR, but the transformation worker cannot rewrite non-object metadata.
        writeJar(candidate.input().toPath(), Map.of(MetadataReader.FMJ, "[]".getBytes(UTF_8)));
        try {
            var failure = assertThrows(RuntimeException.class,
                    () -> transformer.transform(List.of(candidate), List.of()));
            assertEquals("Error transforming input.jar", failure.getMessage());
            assertThrows(NullPointerException.class, service::getBytecodeProvider);
        } finally {
            service.setLoader(null);
        }
    }

    private static MixinServiceProbe probeService() {
        MixinBootstrap.init();
        return (MixinServiceProbe) MixinService.getService();
    }

    private static PortableRuntimeEnvironment environment(Path directory, String cacheVersion) throws IOException {
        Path clean = writeJar(directory.resolve("clean.jar"), Map.of());
        return new PortableRuntimeEnvironment(directory, directory.resolve("audit.txt"), clean,
                directory.resolve("adapter.jar"), "26.3") {
            @Override
            public String getJarCacheVersion() {
                return cacheVersion;
            }
        };
    }

    private static TransformableJar candidate(Path directory, PortableRuntimeEnvironment environment,
            JarTransformer transformer) throws IOException {
        byte[] metadata = "{\"schemaVersion\":1,\"id\":\"test_mod\",\"version\":\"1\"}".getBytes(UTF_8);
        Path input = writeJar(directory.resolve("input.jar"), Map.of(MetadataReader.FMJ, metadata));
        try (var jar = JarContents.ofPath(input)) {
            var modMetadata = MetadataReader.readModMetadata(jar);
            var jarMetadata = MetadataReader.readJarMetadata(jar, modMetadata, environment);
            return transformer.cacheTransformableJar(input.toFile(), jarMetadata, "test_mod");
        }
    }
}
