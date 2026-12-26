package org.sinytra.connector.transformer.jar;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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
import com.mojang.logging.LogUtils;
import cpw.mods.jarhandling.JarContents;
import cpw.mods.jarhandling.JarContentsBuilder;
import cpw.mods.jarhandling.JarMetadata;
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
import org.sinytra.connector.transformer.transform.TransformProgressMeter;
import org.sinytra.connector.transformer.transform.TransformerUtil;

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

    public List<TransformedFabricModPath> transform(List<TransformableJar> jars, List<Path> libs) {
        List<Path> inputLibs = new ArrayList<>(libs);
        List<TransformableJar> pending = new ArrayList<>();
        for (TransformableJar jar : jars) {
            if (!jar.cacheFile().isUpToDate()) {
                pending.add(jar);
            }
            inputLibs.add(jar.input().toPath());
        }

        var results = pending.isEmpty() ? Map.<TransformableJar, AuditTrail>of() : transformJars(pending, inputLibs);
        // Discovery order must not depend on which mods were cached.
        return jars.stream()
                .map(jar -> new TransformedFabricModPath(jar.input().toPath(), jar.modPath(), results.get(jar)))
                .toList();
    }

    public TransformableJar cacheTransformableJar(File input) throws IOException {
        return cacheTransformableJar(input, "");
    }

    public TransformableJar cacheNestedJar(Path input) throws IOException {
        // NestedJars stores each artifact under its digest, independent of the containing mod.
        String digest = input.getParent().getFileName().toString();
        return cacheTransformableJar(input.toFile(), digest.substring(0, 12) + "-");
    }

    private TransformableJar cacheTransformableJar(File input, String prefix) throws IOException {
        String name = input.getName();
        int extension = name.lastIndexOf('.');
        String stem = extension < 0 ? name : name.substring(0, extension);
        Path output = this.environment.createCachedJarPath(prefix + stem);

        FabricModFileMetadata metadata = FabricJarReader.readModMetadata(input, this.environment);
        FabricModPath path = new FabricModPath(output, metadata);
        TransformerUtil.CacheFile cacheFile = TransformerUtil.getCached(input.toPath(), output,
                this.plugins.cacheVersion());
        String moduleName = getModuleName(input.toPath());
        return new TransformableJar(input, path, cacheFile, moduleName);
    }

    private Map<TransformableJar, AuditTrail> transformJars(List<TransformableJar> paths, List<Path> libs) {
        Stopwatch stopwatch = Stopwatch.createStarted();
        ClassLookup cleanLookup = this.environment.getCleanClassLookup();
        TransformProgressMeter progress = this.environment.createProgressMeter("[Connector] Transforming Jars",
                paths.size());

        // ART also parallelizes class processing. Split the available workers across the active jars.
        int processors = Runtime.getRuntime().availableProcessors();
        int parallelJars = Math.min(paths.size(), processors);
        try (Closeable cleanResource = cleanLookup instanceof Closeable resource ? resource : null;
                ClassProvider provider = this.environment.getRuntimeClassProvider(libs);
                ExecutorService executor = Executors.newFixedThreadPool(parallelJars)) {
            this.environment.setGlobalBytecodeLoader(name -> provider.getClassBytes(name.replace('.', '/'))
                    .orElseThrow(() -> new ClassNotFoundException(name)));
            var instance = new JarTransformInstance(this.environment, provider, cleanLookup, libs, this.plugins,
                    processors / parallelJars);

            List<Callable<AuditTrail>> tasks = paths.stream()
                    .<Callable<AuditTrail>>map(jar -> () -> {
                        var audit = jar.transform(instance);
                        progress.increment();
                        return audit;
                    })
                    .toList();

            List<Future<AuditTrail>> futures = executor.invokeAll(tasks, 1, TimeUnit.HOURS);
            var results = new HashMap<TransformableJar, AuditTrail>();
            for (int index = 0; index < paths.size(); index++) {
                var jar = paths.get(index);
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
            // Never cache a jar before the companion classes it references have been written.
            results.forEach((jar, audit) -> {
                if (audit == null || !audit.hasFailingMixins()) {
                    jar.cacheFile().save();
                }
            });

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

    @Nullable
    private static String getModuleName(Path path) {
        try (JarContents contents = new JarContentsBuilder().paths(path).build()) {
            JarMetadata metadata = JarMetadata.from(contents);
            return metadata.descriptor().name();
        } catch (IOException e) {
            LOGGER.error("Error reading jar contents from {}", path, e);
            return null;
        }
    }

    public record FabricModPath(Path path, FabricModFileMetadata metadata) {
    }

    public record TransformedFabricModPath(Path input, FabricModPath output, @Nullable AuditTrail auditTrail) {
    }

    public record TransformableJar(File input, FabricModPath modPath, TransformerUtil.CacheFile cacheFile,
            String moduleName) {
        @Nullable
        AuditTrail transform(JarTransformInstance instance) throws IOException {
            Files.deleteIfExists(this.modPath.path());
            return instance.transformJar(this.input, this.modPath.path(), this.modPath.metadata());
        }
    }
}
