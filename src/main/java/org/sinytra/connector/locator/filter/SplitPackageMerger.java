package org.sinytra.connector.locator.filter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarFile;

import com.mojang.logging.LogUtils;
import cpw.mods.jarhandling.JarContents;
import cpw.mods.jarhandling.JarContentsBuilder;
import cpw.mods.jarhandling.SecureJar;
import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.api.IModuleLayerManager;
import cpw.mods.niofs.union.UnionPathFilter;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.locating.IModFile.Type;

import org.sinytra.connector.transformer.jar.FabricModFileMetadata;
import org.sinytra.connector.transformer.jar.JarTransformer.FabricModPath;

public final class SplitPackageMerger {
    private static final Logger LOGGER = LogUtils.getLogger();

    private SplitPackageMerger() {
    }

    public static List<FilteredModPath> mergeSplitPackages(List<FabricModPath> paths, Collection<IModFile> existing,
            Set<IModFile> superseded, Set<Path> pluginLibraries) throws IOException {
        var installed = installedPackages(existing, superseded);
        Map<String, PackageOwner> owners = new HashMap<>();
        List<PackageOwner> jars = new ArrayList<>();

        for (var input : paths) {
            // Plugin dependencies need their own multi-release module descriptor before the game layer exists.
            if (pluginLibraries.contains(input.path())) {
                jars.add(new PackageOwner(input, Type.LIBRARY));
                continue;
            }

            var type = input.metadata().generated() ? Type.GAMELIBRARY : Type.MOD;
            var current = new PackageOwner(input, type);
            jars.add(current);

            try (var jar = JarContents.of(input.path())) {
                for (String name : jar.getPackages()) {
                    if (installed.containsKey(name)) {
                        current.excluded.add(name);
                        continue;
                    }

                    // The first jar in discovery order owns a shared package, even if two files
                    // would receive the same automatic module name.
                    var owner = owners.putIfAbsent(name, current);
                    if (owner != null) {
                        owner.includes.computeIfAbsent(input.path(), path -> new HashSet<>()).add(name);
                        current.excluded.add(name);
                    }
                }
            }
            if (!current.excluded.isEmpty()) {
                reportNativeConflicts(input.path(), installed);
            }
        }
        return jars.stream().map(PackageOwner::finish).toList();
    }

    private record NativeOwner(String name, ClassLookup classes) {
    }

    private interface ClassLookup {
        boolean contains(String path) throws IOException;
    }

    private static Map<String, NativeOwner> installedPackages(Collection<IModFile> existing,
            Set<IModFile> superseded) {
        Map<String, NativeOwner> packages = new HashMap<>();
        for (var file : existing) {
            if (!superseded.contains(file)) {
                var owner = new NativeOwner(file.getFileName(), path -> Files.isRegularFile(file.findResource(path)));
                file.getSecureJar().moduleDataProvider().descriptor().packages()
                        .forEach(name -> packages.put(name, owner));
            }
        }

        var manager = Launcher.INSTANCE.findLayerManager().orElseThrow();
        for (var layer : List.of(IModuleLayerManager.Layer.BOOT, IModuleLayerManager.Layer.SERVICE)) {
            for (var module : manager.getLayer(layer).orElseThrow().modules()) {
                var owner = new NativeOwner(module.getName(), path -> {
                    try (var stream = module.getResourceAsStream(path)) {
                        return stream != null;
                    }
                });
                module.getPackages().forEach(name -> packages.put(name, owner));
            }
        }
        return packages;
    }

    // JPMS cannot add classes to an already owned package. Warn once per conflicting owner instead
    // of rejecting working integrations that intentionally bundle another version of a native library.
    private static void reportNativeConflicts(Path input, Map<String, NativeOwner> installed) throws IOException {
        try (var jar = new JarFile(input.toFile(), false)) {
            Set<String> reported = new HashSet<>();
            var entries = jar.entries();
            while (entries.hasMoreElements()) {
                String path = entries.nextElement().getName();
                int separator = path.lastIndexOf('/');
                if (separator <= 0 || !path.endsWith(".class") || path.startsWith("META-INF/")) {
                    continue;
                }
                String pkg = path.substring(0, separator).replace('/', '.');
                var owner = installed.get(pkg);
                if (owner != null && !reported.contains(owner.name()) && !owner.classes().contains(path)) {
                    reported.add(owner.name());
                    LOGGER.warn(
                            "Native {} owns package {} but lacks {} from {}. Classes requiring it may fail to load; check library versions.",
                            owner.name(), pkg, path, input.getFileName());
                }
            }
        }
    }

    private static final class PackageOwner {
        private final FabricModPath input;
        private final Type type;
        private final Map<Path, Set<String>> includes = new LinkedHashMap<>();
        private final Set<String> excluded = new HashSet<>();

        PackageOwner(FabricModPath input, Type type) {
            this.input = input;
            this.type = type;
        }

        FilteredModPath finish() {
            Path[] paths = {input.path()};
            if (type == Type.LIBRARY) {
                return new FilteredModPath(paths, null, input.metadata(), type);
            }

            if (!includes.isEmpty()) {
                // JarContents reads manifests directly from each base path. Provide a filtered
                // filesystem so metadata and services from the contributing jars stay private.
                var additional = new JarContentsBuilder()
                        .paths(includes.keySet().toArray(Path[]::new))
                        .pathFilter(this::include)
                        .build();
                paths = new Path[]{input.path(), SecureJar.from(additional).getRootPath()};
            }

            var tracker = new PackageTracker(excluded);
            UnionPathFilter filter = (path, base) -> !path.startsWith("META-INF/versions/")
                    && (!path.endsWith(".class") || tracker.test(path, base));
            return new FilteredModPath(paths, filter, input.metadata(), type);
        }

        private boolean include(String path, Path source) {
            int separator = path.lastIndexOf('/');
            if (separator == path.length() - 1) {
                return true;
            }
            return separator > 0 && path.endsWith(".class")
                    && includes.get(source).contains(path.substring(0, separator).replace('/', '.'));
        }
    }

    public record FilteredModPath(Path[] paths, @Nullable UnionPathFilter filter, FabricModFileMetadata metadata,
            Type type) {
    }
}
