package org.sinytra.connector.locator.filter;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import cpw.mods.jarhandling.JarContents;
import cpw.mods.jarhandling.JarContentsBuilder;
import cpw.mods.jarhandling.SecureJar;
import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.api.IModuleLayerManager;
import cpw.mods.niofs.union.UnionPathFilter;
import org.jetbrains.annotations.Nullable;

import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.locating.IModFile.Type;

import org.sinytra.connector.transformer.jar.FabricModFileMetadata;
import org.sinytra.connector.transformer.jar.JarTransformer.FabricModPath;

public final class SplitPackageMerger {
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
                    if (installed.contains(name)) {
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
        }
        return jars.stream().map(PackageOwner::finish).toList();
    }

    private static Set<String> installedPackages(Collection<IModFile> existing, Set<IModFile> superseded) {
        Set<String> packages = new HashSet<>();
        for (var file : existing) {
            if (!superseded.contains(file)) {
                packages.addAll(file.getSecureJar().moduleDataProvider().descriptor().packages());
            }
        }

        var manager = Launcher.INSTANCE.findLayerManager().orElseThrow();
        for (var layer : List.of(IModuleLayerManager.Layer.BOOT, IModuleLayerManager.Layer.SERVICE)) {
            for (var module : manager.getLayer(layer).orElseThrow().modules()) {
                packages.addAll(module.getPackages());
            }
        }
        return packages;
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
                    && tracker.test(path, base);
            return new FilteredModPath(paths, filter, input.metadata(), type);
        }

        private boolean include(String path, Path source) {
            int separator = path.lastIndexOf('/');
            if (separator == path.length() - 1) {
                return true;
            }
            return separator > 0 && includes.get(source).contains(path.substring(0, separator).replace('/', '.'));
        }
    }

    public record FilteredModPath(Path[] paths, @Nullable UnionPathFilter filter, FabricModFileMetadata metadata,
            Type type) {
    }
}
