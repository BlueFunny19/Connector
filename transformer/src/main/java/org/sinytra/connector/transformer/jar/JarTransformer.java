package org.sinytra.connector.transformer.jar;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.google.common.base.Stopwatch;
import com.google.common.hash.Hashing;
import com.mojang.logging.LogUtils;
import net.fabricmc.loader.impl.metadata.LoaderModMetadata;
import net.fabricmc.loader.impl.util.SystemProperties;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.Marker;
import org.slf4j.MarkerFactory;
import org.spongepowered.asm.mixin.transformer.ClassInfo;

import net.neoforged.art.api.ClassProvider;

import org.sinytra.adapter.api.AuditTrail;
import org.sinytra.adapter.api.ClassLookup;
import org.sinytra.connector.transformer.TransformerEnvironment;
import org.sinytra.connector.transformer.plugin.PluginManager;
import org.sinytra.connector.transformer.transform.RefmapRemapper;
import org.sinytra.connector.transformer.transform.TransformProgressMeter;
import org.sinytra.connector.transformer.transform.TransformerUtil;
import org.sinytra.connector.transformer.transform.TransformerUtil.CacheFile;

public final class JarTransformer {
    public static final String SOURCE_NAMESPACE = "intermediary";
    public static final String OBF_NAMESPACE = "mojang";
    public static final Marker TRANSFORM_MARKER = MarkerFactory.getMarker("TRANSFORM");
    private static final Logger LOGGER = LogUtils.getLogger();

    private final TransformerEnvironment environment;
    private final PluginManager plugins;

    public JarTransformer(TransformerEnvironment environment) {
        this.environment = environment;
        String cacheVersion = environment.getJarCacheVersion();
        if (Boolean.getBoolean(SystemProperties.DISABLE_ENVIRONMENT_STRIP)) {
            cacheVersion += ",no-strip";
        }
        this.plugins = PluginManager.load(cacheVersion);
    }

    public List<TransformedFabricModPath> transform(List<TransformableJar> jars, List<Path> libs) throws IOException {
        List<Path> inputLibs = new ArrayList<>(libs);
        for (var jar : jars) {
            inputLibs.add(jar.input().toPath());
        }

        // Resolve once, using the same classpath order and bytes for validation and transformation.
        var external = new HashMap<String, String>();
        var sources = new ArrayList<String>(jars.size());
        var fingerprints = new ArrayList<String>(jars.size());
        for (var jar : jars) {
            String digest = TransformerUtil.digest(jar.input().toPath());
            sources.add(digest);
            fingerprints.add(inputFingerprint(digest, jar.modPath().metadata().externalRefmaps(), inputLibs, external));
        }

        // Class hierarchy links cross input jars. An external refmap affects only its own consumers
        // and the shared adapter, not the inheritance graph.
        String base = this.plugins.cacheVersion();
        String version = inputVersion(base, sources);
        String adapterVersion = external.isEmpty() ? version : inputVersion(base, fingerprints);
        CacheFile generated = generatedCache(this.environment.getGeneratedJarPath(), adapterVersion);

        Map<TransformableJar, CacheFile> caches = new HashMap<>();
        List<TransformableJar> pending = new ArrayList<>();
        for (int i = 0; i < jars.size(); i++) {
            var jar = jars.get(i);
            CacheFile cache = TransformerUtil.getCached(null, jar.modPath().path(),
                    version + "," + fingerprints.get(i), generated);
            caches.put(jar, cache);
            if (!cache.isUpToDate()) {
                pending.add(jar);
            }
        }

        var results = pending.isEmpty()
                ? Map.<TransformableJar, AuditTrail>of()
                : transformJars(caches, pending, inputLibs, generated, external);
        // Discovery order must not depend on which mods were cached.
        return jars.stream()
                .map(jar -> new TransformedFabricModPath(jar.input().toPath(), jar.modPath(), results.get(jar)))
                .toList();
    }

    static String inputVersion(String version, List<String> inputs) {
        var producers = Hashing.sha256().newHasher();
        for (String input : inputs) {
            producers.putString(input, StandardCharsets.UTF_8);
        }
        return version + ",producers=" + producers.hash();
    }

    static CacheFile generatedCache(Path path, String version) throws IOException {
        CacheFile generated = TransformerUtil.getCached(null, path, version);
        if (!generated.isUpToDate()) {
            generated.discard();
        }
        return generated;
    }

    static String inputFingerprint(String digest, Collection<String> refmaps, List<Path> libs,
            Map<String, String> external) throws IOException {
        if (refmaps.isEmpty()) {
            return digest;
        }
        var hash = Hashing.sha256().newHasher().putString(digest, StandardCharsets.UTF_8);
        for (String name : refmaps) {
            if (!external.containsKey(name)) {
                external.put(name, RefmapRemapper.findRefmapOnClasspath(name, libs));
            }
            String content = external.get(name);
            hash.putInt(name.length()).putString(name, StandardCharsets.UTF_8);
            hash.putInt(content == null ? -1 : content.length());
            if (content != null) {
                hash.putString(content, StandardCharsets.UTF_8);
            }
        }
        return hash.hash().toString();
    }

    public TransformableJar readTransformableJar(Path path, boolean nested, @Nullable LoaderModMetadata discovered)
            throws IOException {
        // NestedJars stores each artifact under its digest, independent of the containing mod.
        String prefix = nested ? path.getParent().getFileName().toString().substring(0, 12) + "-" : "";
        File input = path.toFile();
        String name = input.getName();
        int extension = name.lastIndexOf('.');
        String stem = extension < 0 ? name : name.substring(0, extension);
        Path output = this.environment.createCachedJarPath(prefix + stem);

        FabricModFileMetadata metadata = FabricJarReader.readModMetadata(input, this.environment, discovered);
        FabricModPath modPath = new FabricModPath(output, metadata);
        return new TransformableJar(input, modPath);
    }

    private Map<TransformableJar, AuditTrail> transformJars(Map<TransformableJar, CacheFile> caches,
            List<TransformableJar> pending, List<Path> libs, CacheFile generated, Map<String, String> external) {
        Stopwatch stopwatch = Stopwatch.createStarted();
        ClassLookup cleanLookup = this.environment.getCleanClassLookup();
        TransformProgressMeter progress = this.environment.createProgressMeter("[Connector] Transforming Jars",
                pending.size());

        // ART also parallelizes class processing. Split the available workers across the active jars.
        int processors = Runtime.getRuntime().availableProcessors();
        int parallelJars = Math.min(pending.size(), processors);
        try (Closeable cleanResource = cleanLookup instanceof Closeable resource ? resource : null;
                ClassProvider provider = this.environment.getRuntimeClassProvider(libs);
                ExecutorService executor = Executors.newFixedThreadPool(parallelJars)) {
            this.environment.setGlobalBytecodeLoader(name -> provider.getClassBytes(name.replace('.', '/'))
                    .orElseThrow(() -> new ClassNotFoundException(name)));
            var inputs = caches.keySet().stream()
                    .filter(jar -> !jar.modPath().metadata().generated()).map(TransformableJar::input);
            var instance = new JarTransformInstance(this.environment, provider, cleanLookup, libs, this.plugins,
                    generated, external, inputs, processors / parallelJars);

            List<Callable<AuditTrail>> tasks = pending.stream()
                    .<Callable<AuditTrail>>map(jar -> () -> {
                        var audit = jar.transform(instance);
                        progress.increment();
                        return audit;
                    })
                    .toList();

            List<Future<AuditTrail>> futures = executor.invokeAll(tasks, 1, TimeUnit.HOURS);
            var results = new HashMap<TransformableJar, AuditTrail>();
            for (int index = 0; index < pending.size(); index++) {
                var jar = pending.get(index);
                var future = futures.get(index);
                if (future.isCancelled()) {
                    throw new IllegalStateException("Timed out transforming " + jar.input().getName());
                }

                try {
                    results.put(jar, future.get());
                } catch (ExecutionException e) {
                    throw this.environment.onTransformationError("Error transforming " + jar.input().getName(),
                            e.getCause());
                }
            }

            instance.getBfu().saveGeneratedAdapterJar();
            instance.saveAuditReport();
            // The generator carries existing classes forward. A partial rebuild can change the
            // shared jar's digest, so cached consumers also need the new stamp.
            for (var entry : caches.entrySet()) {
                var cache = entry.getValue();
                if (cache.isUpToDate() && !generated.isUpToDate()) {
                    continue;
                }
                var audit = results.get(entry.getKey());
                if (audit == null || !audit.hasFailingMixins()) {
                    cache.save();
                }
            }

            LOGGER.debug(TRANSFORM_MARKER, "Processed all jars in {} ms", stopwatch.elapsed(TimeUnit.MILLISECONDS));
            return results;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw this.environment.onTransformationError("Interrupted while transforming mods", e);
        } catch (IOException e) {
            throw this.environment.onTransformationError("Failed to finish mod transformation", e);
        } finally {
            cleanupEnvironment();
            progress.complete();
        }
    }

    @SuppressWarnings("unchecked")
    private void cleanupEnvironment() {
        this.environment.setGlobalBytecodeLoader(null);
        try {
            MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(ClassInfo.class, MethodHandles.lookup());

            // Remove cached class infos, which might not be up-to-date
            VarHandle cacheField = lookup.findStaticVarHandle(ClassInfo.class, "cache", Map.class);
            Map<String, ClassInfo> cache = (Map<String, ClassInfo>) cacheField.get();
            cache.clear();

            VarHandle objectField = lookup.findStaticVarHandle(ClassInfo.class, "OBJECT", ClassInfo.class);
            ClassInfo object = (ClassInfo) objectField.get();

            cache.put("java/lang/Object", object);
        } catch (Throwable t) {
            LOGGER.error("Error cleaning up after jar transformation", t);
        }
    }

    public record FabricModPath(Path path, FabricModFileMetadata metadata) {
    }

    public record TransformedFabricModPath(Path input, FabricModPath output, @Nullable AuditTrail auditTrail) {
    }

    public record TransformableJar(File input, FabricModPath modPath) {
        @Nullable
        AuditTrail transform(JarTransformInstance instance) throws IOException {
            Path output = this.modPath.path();
            Path temporary = Files.createTempFile(output.getParent(), "transform-", ".jar");
            try {
                var audit = instance.transformJar(this.input, temporary, this.modPath.metadata());
                TransformerUtil.replace(temporary, output);
                return audit;
            } finally {
                Files.deleteIfExists(temporary);
            }
        }
    }
}
