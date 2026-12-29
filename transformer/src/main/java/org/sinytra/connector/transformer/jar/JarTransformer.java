package org.sinytra.connector.transformer.jar;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.google.common.base.Stopwatch;
import com.mojang.logging.LogUtils;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.Marker;
import org.slf4j.MarkerFactory;
import org.spongepowered.asm.mixin.transformer.ClassInfo;

import net.neoforged.art.api.ClassProvider;
import net.neoforged.fml.jarcontents.JarContents;

import org.sinytra.adapter.api.AuditTrail;
import org.sinytra.adapter.util.AdapterUtil;
import org.sinytra.connector.transformer.TransformerEnvironment;
import org.sinytra.connector.transformer.plugin.PluginManager;
import org.sinytra.connector.transformer.transform.TransformProgressMeter;
import org.sinytra.connector.transformer.transform.TransformerUtil;

public final class JarTransformer {
    public static final Marker TRANSFORM_MARKER = MarkerFactory.getMarker("TRANSFORM");
    private static final Logger LOGGER = LogUtils.getLogger();

    private final TransformerEnvironment environment;

    public JarTransformer(TransformerEnvironment environment) {
        this.environment = environment;
    }

    public List<TransformedFabricModPath> transform(List<TransformableJar> jars, List<Path> libraries) {
        Path generated = this.environment.getGeneratedJarPath();
        try {
            if (jars.isEmpty()) {
                TransformationCache.invalidate(generated);
                return List.of();
            }

            String version = this.environment.getJarCacheVersion();
            PluginManager plugins = PluginManager.load(version == null ? "" : version);
            TransformationCache cache = null;
            if (version != null && Boolean.parseBoolean(System.getProperty("connector.cache.enabled", "true"))
                    && libraries.stream().allMatch(Files::isRegularFile)) {
                var aliases = this.environment.getDependencyConfiguration();
                String key = plugins.cacheVersion() + (aliases == null ? "" : aliases.cacheKey());
                cache = new TransformationCache(generated, key, jars, libraries);
                if (cache.isCurrent()) {
                    LOGGER.info(TRANSFORM_MARKER, "Reusing {} transformed jars", jars.size());
                    return jars.stream()
                            .map(jar -> new TransformedFabricModPath(jar.input().toPath(), jar.modPath(), null))
                            .toList();
                }
            }

            // A class may inherit from any of the other inputs. Never mix outputs from different runs.
            TransformationCache.invalidate(generated);
            List<Path> classPath = new ArrayList<>(libraries.size() + jars.size());
            classPath.addAll(libraries);
            jars.forEach(jar -> classPath.add(jar.input().toPath()));
            var results = transformJars(jars, classPath, plugins);
            // A cache hit carries no audit. Failed mixins must therefore be re-evaluated on every launch,
            // including when the safeguard was temporarily disabled.
            if (cache != null && results.stream().noneMatch(TransformedFabricModPath::hasFailingMixins)) {
                cache.save();
            }
            return results;
        } catch (IOException e) {
            throw this.environment.onTransformationError("Failed to prepare transformed Fabric mods", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw this.environment.onTransformationError("Interrupted while transforming Fabric mods", e);
        }
    }

    public TransformableJar cacheTransformableJar(File input, FabricModFileMetadata metadata, String name)
            throws IOException {
        return new TransformableJar(input, new FabricModPath(this.environment.createCachedJarPath(name), metadata));
    }

    private List<TransformedFabricModPath> transformJars(List<TransformableJar> jars, List<Path> libraries,
            PluginManager plugins) throws IOException, InterruptedException {
        Stopwatch stopwatch = Stopwatch.createStarted();
        int processors = Runtime.getRuntime().availableProcessors();
        int parallelJars = Math.min(processors, jars.size());
        var progress = this.environment.createProgressMeter("[Connector] Transforming Jars", jars.size());
        try {
            var clean = this.environment.getCleanClassLookup();
            try (Closeable cleanResource = clean instanceof Closeable resource ? resource : null;
                    ClassProvider provider = this.environment.getRuntimeClassProvider(libraries)) {
                try {
                    this.environment.setGlobalBytecodeLoader(name -> provider.getClassBytes(name.replace('.', '/'))
                            .orElseThrow(() -> new ClassNotFoundException(name)));
                    try {
                        var instance = new JarTransformInstance(this.environment, computePackages(libraries), clean,
                                plugins, processors / parallelJars);
                        var results = runWorkers(jars, parallelJars, instance, progress);
                        instance.getBfu().saveGeneratedAdapterJar();
                        instance.saveAuditReport();
                        LOGGER.info(TRANSFORM_MARKER, "Transformed {} jars in {} ms", jars.size(),
                                stopwatch.elapsed(TimeUnit.MILLISECONDS));
                        return results;
                    } finally {
                        resetMixinClassMetadata();
                    }
                } finally {
                    this.environment.setGlobalBytecodeLoader(null);
                }
            }
        } finally {
            progress.complete();
        }
    }

    private List<TransformedFabricModPath> runWorkers(List<TransformableJar> jars, int parallelJars,
            JarTransformInstance instance, TransformProgressMeter progress) throws InterruptedException {
        var tasks = jars.stream().<Callable<TransformedFabricModPath>>map(jar -> () -> {
            var result = jar.transform(instance);
            progress.increment();
            return result;
        }).toList();
        try (var executor = Executors.newFixedThreadPool(parallelJars,
                Thread.ofPlatform().name("Connector TX ", 0).factory())) {
            var futures = executor.invokeAll(tasks, 1, TimeUnit.HOURS);
            var results = new ArrayList<TransformedFabricModPath>(jars.size());
            for (int i = 0; i < futures.size(); i++) {
                var future = futures.get(i);
                if (future.isCancelled()) {
                    throw new IllegalStateException("Timed out transforming " + jars.get(i).input());
                }
                try {
                    results.add(future.get());
                } catch (ExecutionException e) {
                    throw this.environment.onTransformationError("Error transforming " + jars.get(i).input().getName(),
                            e.getCause());
                }
            }
            return results;
        }
    }

    private static Collection<String> computePackages(Collection<Path> paths) throws IOException {
        Collection<String> packages = new HashSet<>();
        for (Path library : paths) {
            try (JarContents contents = JarContents.ofPath(library)) {
                for (String pkg : TransformerUtil.getPackages(contents)) {
                    packages.add(AdapterUtil.shortenPackage(pkg));
                }
            }
        }
        return packages;
    }

    @SuppressWarnings("unchecked")
    private static void resetMixinClassMetadata() {
        try {
            // Discard untransformed class info before restoring the game loader's view of the world.
            var lookup = MethodHandles.privateLookupIn(ClassInfo.class, MethodHandles.lookup());
            var cache = (Map<String, ClassInfo>) lookup.findStaticVarHandle(ClassInfo.class, "cache", Map.class).get();
            ClassInfo object = (ClassInfo) lookup.findStaticVarHandle(ClassInfo.class, "OBJECT", ClassInfo.class).get();
            cache.clear();
            cache.put("java/lang/Object", object);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Unable to reset Mixin class metadata", e);
        }
    }

    public record FabricModPath(Path path, FabricModFileMetadata metadata) {
    }

    public record TransformedFabricModPath(Path input, FabricModPath output, @Nullable AuditTrail auditTrail) {
        public boolean hasFailingMixins() {
            return this.auditTrail != null && this.auditTrail.hasFailingMixins();
        }
    }

    public record TransformableJar(File input, FabricModPath modPath) {
        private TransformedFabricModPath transform(JarTransformInstance instance) throws IOException {
            Path output = this.modPath.path();
            Path temporary = Files.createTempFile(output.getParent(), "connector-", ".jar");
            try {
                AuditTrail audit = instance.transformJar(this.input, temporary, this.modPath.metadata());
                TransformerUtil.replace(temporary, output);
                return new TransformedFabricModPath(this.input.toPath(), this.modPath, audit);
            } finally {
                Files.deleteIfExists(temporary);
            }
        }
    }
}
