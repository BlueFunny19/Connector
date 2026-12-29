package org.sinytra.connector.transformer.runner;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import com.google.common.io.MoreFiles;
import com.google.common.io.RecursiveDeleteOption;
import net.fabricmc.loader.impl.Constants;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.launch.MixinBootstrap;

import net.neoforged.art.api.ClassProvider;
import net.neoforged.fml.jarcontents.JarContents;
import net.neoforged.fml.loading.moddiscovery.readers.JarModsDotTomlModFileReader;
import net.neoforged.neoforgespi.locating.IModFileReader;
import net.neoforged.neoforgespi.locating.ModFileDiscoveryAttributes;

import org.sinytra.connector.transformer.jar.JarTransformer;
import org.sinytra.connector.transformer.jar.JarTransformer.TransformableJar;
import org.sinytra.connector.transformer.jar.MetadataReader;
import org.sinytra.connector.transformer.jar.SimpleClassLookup;
import org.sinytra.connector.transformer.runner.discovery.JarInspector;
import org.sinytra.connector.transformer.runner.discovery.ProbeModDiscoverer;
import org.sinytra.connector.transformer.transform.FabricMetadataTransformer;

public class PortableTransformerFrontend {
    private static final Logger LOGGER = LoggerFactory.getLogger(PortableTransformerFrontend.class);
    private static final IModFileReader READER = new JarModsDotTomlModFileReader();
    private static final Pattern GAME_VERSION = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._+-]*");

    public record TransformOutput(boolean success, @Nullable String primaryModid) {
    }

    public TransformOutput transform(List<Path> sources, Path outputDir, Path primarySource, Path cleanPath,
            List<Path> classPath, String gameVersion) throws IOException {
        Files.createDirectories(outputDir);
        Path auditLog = outputDir.resolve("audit_log.txt");
        Path generatedJar = outputDir.resolve("generated.jar");
        Path generatedStamp = outputDir.resolve("generated.jar.input");
        var previousArtifacts = List.of(auditLog, generatedJar, generatedStamp);
        for (Path artifact : previousArtifacts) {
            checkOutputPath(artifact, sources, cleanPath, classPath);
        }
        for (Path artifact : previousArtifacts) {
            Files.deleteIfExists(artifact);
        }

        validateInputs(sources, cleanPath, classPath, gameVersion);
        Path primaryPath = primarySource.toRealPath();
        try (var clean = openCleanClassLookup(cleanPath);
                var extraction = new ExtractionDirectory(Files.createTempDirectory(outputDir, ".probe-nested-"))) {
            // Keep ownership here, including when a native conflict skips transformation.
            var environment = new PortableRuntimeEnvironment(outputDir, auditLog, () -> clean::getClass, generatedJar,
                    gameVersion);
            var libraries = new ArrayList<>(classPath);
            var discovered = new JarInspector(environment, extraction.path()).discover(sources, libraries);
            var primary = discovered.stream()
                    .filter(jar -> jar.path().equals(primaryPath))
                    .findFirst()
                    .orElseThrow(
                            () -> new IllegalArgumentException("Primary source is not a Fabric mod: " + primarySource));
            String primaryModid = primary.metadata().modMetadata().getId();

            var transformer = new JarTransformer(environment);
            var candidates = new ArrayList<TransformableJar>(discovered.size());
            for (var jar : discovered) {
                candidates
                        .add(transformer.cacheTransformableJar(jar.path().toFile(), jar.metadata(), jar.outputName()));
            }
            invalidateTransformedJars(candidates, sources, cleanPath, classPath);

            List<Path> resolved = ProbeModDiscoverer.resolveClassPath(libraries, extraction.path());
            NativeLibraries librariesInfo = scanNativeLibraries(resolved);
            if (isProvidedByNativeMod(primaryModid, librariesInfo.ids())) {
                LOGGER.error("Primary mod {} is already provided by a native mod", primaryModid);
                return new TransformOutput(false, primaryModid);
            }

            candidates.removeIf(
                    jar -> isProvidedByNativeMod(jar.modPath().metadata().modMetadata().getId(), librariesInfo.ids()));
            Path coremodsPath = librariesInfo.coremods();
            try (JarContents coremods = coremodsPath != null ? JarContents.ofPath(coremodsPath) : null) {
                if (coremods != null) {
                    environment.setCoremodsFile(READER.read(coremods, ModFileDiscoveryAttributes.DEFAULT));
                }
                MixinBootstrap.init();
                return analyze(transformer, candidates, resolved, primaryModid);
            }
        }
    }

    private static SimpleClassLookup openCleanClassLookup(Path clean) throws IOException {
        try {
            return new SimpleClassLookup(ClassProvider.fromPaths(clean));
        } catch (RuntimeException e) {
            if (e.getCause() instanceof IOException) {
                throw new IOException("Cannot read clean Minecraft jar: " + clean, e);
            }
            throw e;
        }
    }

    private static void validateInputs(List<Path> sources, Path clean, List<Path> classPath, String gameVersion) {
        if (!GAME_VERSION.matcher(gameVersion).matches()) {
            throw new IllegalArgumentException("Invalid game version for output filenames: " + gameVersion);
        }
        if (!Files.isRegularFile(clean) || !Files.isReadable(clean)) {
            throw new IllegalArgumentException("Clean Minecraft jar is not a readable file: " + clean);
        }
        for (Path source : sources) {
            if (!Files.isRegularFile(source) || !Files.isReadable(source)) {
                throw new IllegalArgumentException("Source jar is not a readable file: " + source);
            }
        }
        for (Path library : classPath) {
            if (!(Files.isRegularFile(library) || Files.isDirectory(library)) || !Files.isReadable(library)) {
                throw new IllegalArgumentException("Classpath entry is not a readable file or directory: " + library);
            }
        }
    }

    private static void invalidateTransformedJars(List<TransformableJar> candidates, List<Path> sources, Path clean,
            List<Path> classPath) throws IOException {
        var artifacts = new ArrayList<Path>(candidates.size() * 2);
        for (var candidate : candidates) {
            Path jar = candidate.modPath().path();
            Path stamp = jar.resolveSibling(jar.getFileName() + ".input");
            checkOutputPath(jar, sources, clean, classPath);
            checkOutputPath(stamp, sources, clean, classPath);
            artifacts.add(jar);
            artifacts.add(stamp);
        }
        for (Path artifact : artifacts) {
            Files.deleteIfExists(artifact);
        }
    }

    public static void checkOutputPath(Path output, List<Path> sources, Path clean, List<Path> classPath)
            throws IOException {
        if (!Files.exists(output, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        if (!Files.isRegularFile(output, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Probe output is not a regular file: " + output);
        }
        if (isSameFile(output, clean)) {
            throw new IOException("Probe output would overwrite an input: " + output);
        }
        for (Path source : sources) {
            if (isSameFile(output, source)) {
                throw new IOException("Probe output would overwrite an input: " + output);
            }
        }
        for (Path library : classPath) {
            if (isSameFile(output, library)) {
                throw new IOException("Probe output would overwrite an input: " + output);
            }
        }
    }

    private static boolean isSameFile(Path output, Path input) throws IOException {
        return Files.exists(input) && Files.isSameFile(output, input);
    }

    private static TransformOutput analyze(JarTransformer transformer, List<TransformableJar> candidates,
            List<Path> libraries, String primaryModid) {
        var results = transformer.transform(candidates, libraries);
        boolean success = results.size() == candidates.size() && results.stream()
                .noneMatch(JarTransformer.TransformedFabricModPath::hasFailingMixins);
        return new TransformOutput(success, primaryModid);
    }

    private static boolean isProvidedByNativeMod(String id, Set<String> nativeIds) {
        return nativeIds.contains(id) || nativeIds.contains(FabricMetadataTransformer.normalizeModId(id));
    }

    record NativeLibraries(Set<String> ids, @Nullable Path coremods) {
    }

    static NativeLibraries scanNativeLibraries(List<Path> paths) throws IOException {
        var ids = new HashSet<String>();
        Path coremods = null;
        for (Path path : paths) {
            try (JarContents jar = JarContents.ofPath(path)) {
                // Extracted libraries and symlink targets need not retain their published filenames.
                var manifest = jar.getManifest();
                if (coremods == null && manifest != null
                        && "neoforge.coremods".equals(manifest.getMainAttributes().getValue("Automatic-Module-Name"))) {
                    coremods = path;
                }
                // Manifest-only libraries cannot provide mod IDs.
                if (jar.containsFile(JarModsDotTomlModFileReader.MODS_TOML) && MetadataReader.isNeoForgeMod(jar)) {
                    var modFile = READER.read(jar, ModFileDiscoveryAttributes.DEFAULT);
                    if (modFile != null) {
                        for (var mod : modFile.getModInfos()) {
                            ids.add(mod.getModId());
                            if (mod.getModProperties().get(Constants.PROVIDES) instanceof List<?> aliases) {
                                for (var alias : aliases) {
                                    if (alias instanceof String id) {
                                        ids.add(id);
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        return new NativeLibraries(ids, coremods);
    }

    private record ExtractionDirectory(Path path) implements AutoCloseable {
        @Override
        public void close() throws IOException {
            MoreFiles.deleteRecursively(this.path, RecursiveDeleteOption.ALLOW_INSECURE);
        }
    }
}
