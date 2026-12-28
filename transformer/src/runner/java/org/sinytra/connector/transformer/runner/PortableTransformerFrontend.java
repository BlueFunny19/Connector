package org.sinytra.connector.transformer.runner;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.google.common.io.MoreFiles;
import com.google.common.io.RecursiveDeleteOption;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.launch.MixinBootstrap;

import org.sinytra.connector.transformer.jar.JarTransformer;
import org.sinytra.connector.transformer.jar.JarTransformer.TransformableJar;
import org.sinytra.connector.transformer.jar.ModJarMetadata;
import org.sinytra.connector.transformer.jar.NestedJars;
import org.sinytra.connector.transformer.runner.discovery.ProbeModDiscoverer;
import org.sinytra.connector.transformer.transform.FabricMetadataTransformer;

public final class PortableTransformerFrontend {
    private static final Logger LOGGER = LoggerFactory.getLogger(PortableTransformerFrontend.class);

    public record TransformOutput(boolean success, @Nullable String primaryModid) {
    }

    public TransformOutput transform(List<Path> sources, Path outputDir, Path primarySource, Path cleanPath,
            List<Path> classPath, String gameVersion) throws IOException {
        if (!Files.isRegularFile(cleanPath)) {
            throw new IllegalArgumentException("Missing clean Minecraft jar: " + cleanPath);
        }

        MixinBootstrap.init();
        Files.createDirectories(outputDir);
        var workspace = new ProbeWorkspace(outputDir, sources, cleanPath, classPath);
        var environment = new PortableRuntimeEnvironment(workspace, cleanPath, gameVersion);
        var transformer = new JarTransformer(environment);

        // A previous run's extracted file may now be an explicit source or classpath input.
        Path tempDir = Files.createTempDirectory(outputDir, "probe-");
        try {
            return analyze(sources, primarySource, classPath, transformer, tempDir);
        } finally {
            MoreFiles.deleteRecursively(tempDir, RecursiveDeleteOption.ALLOW_INSECURE);
        }
    }

    private static TransformOutput analyze(List<Path> sources, Path primarySource, List<Path> classPath,
            JarTransformer transformer, Path tempDir) throws IOException {
        List<Path> libraries = new ArrayList<>(classPath);
        List<TransformableJar> candidates = discover(sources, tempDir, libraries, transformer);
        String primaryId = candidates.stream()
                .filter(jar -> jar.input().toPath().equals(primarySource))
                .map(jar -> jar.modPath().metadata().modMetadata().getId())
                .findFirst()
                .orElseThrow(
                        () -> new IllegalArgumentException("Primary source is not a Fabric mod: " + primarySource));

        var resolved = ProbeModDiscoverer.resolveClassPath(libraries, tempDir);
        var nativeIds = getNativeIds(resolved);
        if (nativeIds.contains(FabricMetadataTransformer.normalizeModId(primaryId))) {
            LOGGER.error("Primary mod {} is already provided by a native mod", primaryId);
            return new TransformOutput(false, primaryId);
        }

        candidates.removeIf(jar -> {
            String id = jar.modPath().metadata().modMetadata().getId();
            return nativeIds.contains(FabricMetadataTransformer.normalizeModId(id));
        });

        Set<Path> outputs = new HashSet<>();
        for (var jar : candidates) {
            if (!outputs.add(jar.modPath().path())) {
                throw new IllegalArgumentException("Duplicate output filename: " + jar.modPath().path());
            }
        }

        try {
            var results = transformer.transform(candidates, resolved);
            boolean success = results.stream()
                    .allMatch(result -> result.auditTrail() == null || !result.auditTrail().hasFailingMixins());
            return new TransformOutput(success, primaryId);
        } catch (RuntimeException e) {
            LOGGER.error("Failed to transform {}", primarySource, e);
            return new TransformOutput(false, primaryId);
        }
    }

    private static List<TransformableJar> discover(List<Path> sources, Path tempDir, List<Path> libraries,
            JarTransformer transformer) throws IOException {
        var queued = new ArrayDeque<>(sources);
        Set<Path> seen = new HashSet<>();
        List<TransformableJar> candidates = new ArrayList<>();
        while (!queued.isEmpty()) {
            Path path = queued.removeFirst();
            if (!seen.add(path)) {
                continue;
            }

            if (!ModJarMetadata.read(path).fabric()) {
                libraries.add(path);
                continue;
            }

            var jar = transformer.readTransformableJar(path, !sources.contains(path), null);
            candidates.add(jar);
            var entries = jar.modPath().metadata().modMetadata().getJars();
            queued.addAll(NestedJars.extractDeclared(path, entries, tempDir).values());
        }
        return candidates;
    }

    private static Set<String> getNativeIds(List<Path> libraries) throws IOException {
        Set<String> ids = new HashSet<>();
        for (Path library : libraries) {
            if (Files.isRegularFile(library)) {
                for (String id : ModJarMetadata.read(library).nativeIds()) {
                    ids.add(FabricMetadataTransformer.normalizeModId(id));
                }
            }
        }
        return ids;
    }
}
