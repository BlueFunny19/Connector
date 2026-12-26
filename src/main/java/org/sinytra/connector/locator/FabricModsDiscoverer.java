package org.sinytra.connector.locator;

import static net.neoforged.fml.loading.LogMarkers.SCAN;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import com.mojang.logging.LogUtils;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.metadata.ModOrigin;
import net.fabricmc.loader.impl.metadata.LoaderModMetadata;
import net.fabricmc.loader.impl.metadata.ModOriginImpl;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import net.neoforged.fml.loading.ClasspathLocatorUtils;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.fml.loading.ModDirTransformerDiscoverer;
import net.neoforged.fml.loading.StringUtils;

import org.sinytra.connector.ConnectorEarlyLoader;
import org.sinytra.connector.transformer.jar.FabricJarReader;
import org.sinytra.connector.transformer.jar.ModJarMetadata;
import org.sinytra.connector.transformer.jar.NestedJars;
import org.sinytra.connector.transformer.transform.FabricMetadataTransformer;
import org.sinytra.connector.util.ConnectorUtil;

final class FabricModsDiscoverer {
    private static final String ADDITIONAL_MODS_PROPERTY = "connector.additionalModLocations";
    private static final Logger LOGGER = LogUtils.getLogger();

    record Source(Path path, ModOrigin origin, int depth, @Nullable Path parentPath) {
        boolean nested() {
            return parentPath != null;
        }

        boolean hasActiveParent(Map<String, Candidate> selected) {
            if (!nested()) {
                return true;
            }

            var parent = selected.get(origin.getParentModId());
            return parent != null && parent.source().path().equals(parentPath);
        }
    }

    record Candidate(Source source, LoaderModMetadata metadata) {
        String id() {
            return FabricMetadataTransformer.normalizeModId(metadata.getId());
        }
    }

    record Result(Collection<Candidate> mods, Map<Source, ModJarMetadata> nativeJars) {
    }

    private FabricModsDiscoverer() {
    }

    static Result scan(Set<String> loadedIds, Path directory) throws IOException {
        List<Source> pending = new ArrayList<>();
        for (Path path : findSources()) {
            pending.add(new Source(path, new ModOriginImpl(List.of(path)), 0, null));
        }

        var environment = FabricLoader.getInstance().getEnvironmentType();
        List<Candidate> candidates = new ArrayList<>();
        Set<Path> expanded = new HashSet<>();
        Map<String, Candidate> mods = new LinkedHashMap<>();
        Map<Source, ModJarMetadata> nativeJars = new LinkedHashMap<>();

        while (!pending.isEmpty()) {
            for (var source : pending) {
                Path path = source.path();
                ModJarMetadata type = ModJarMetadata.read(path);
                if (!type.fabric()) {
                    if (source.nested()) {
                        nativeJars.put(source, type);
                    }
                    continue;
                }

                if (!source.nested()) {
                    ConnectorEarlyLoader.addConnectorModPath(path);
                }

                var metadata = FabricJarReader.readMetadata(path, DependencyResolver.VERSION_OVERRIDES,
                        DependencyResolver.DEPENDENCY_OVERRIDES.get());
                var candidate = new Candidate(source, metadata);
                String id = candidate.id();
                if (!metadata.loadsInEnvironment(environment) || ConnectorUtil.DISABLED_MODS.contains(id)
                        || loadedIds.contains(id)) {
                    LOGGER.debug(SCAN, "Skipping Fabric mod {} in {}", id, path);
                    continue;
                }

                candidates.add(candidate);
            }

            // Select the parent before expanding it. Otherwise children of an older copy could
            // be attached to a newer copy that never declared them.
            selectCandidates(candidates, mods);
            var next = new ArrayList<Source>();
            for (var candidate : mods.values()) {
                var source = candidate.source();
                if (!expanded.add(source.path())) {
                    continue;
                }

                var children = NestedJars.extractDeclared(source.path(), candidate.metadata().getJars(), directory);
                children.forEach((entry, path) -> next.add(new Source(path,
                        new ModOriginImpl(candidate.id(), entry), source.depth() + 1, source.path())));
            }
            pending = next;
        }

        // The same native library can be bundled by several parents. Register it once, after
        // the owner is known, so a superseded copy cannot hide the surviving one.
        Set<Path> registered = new HashSet<>();
        nativeJars.keySet().removeIf(source -> !source.hasActiveParent(mods) || !registered.add(source.path()));
        return new Result(mods.values(), nativeJars);
    }

    private static void selectCandidates(List<Candidate> candidates, Map<String, Candidate> selected) {
        // A nested upgrade can replace a parent from an earlier level. Reconsider other
        // providers of its children before reading any more nested jars.
        do {
            selected.clear();
            for (var candidate : candidates) {
                selected.merge(candidate.id(), candidate, FabricModsDiscoverer::prefer);
            }
        } while (candidates.removeIf(candidate -> !candidate.source().hasActiveParent(selected)));
    }

    private static Candidate prefer(Candidate first, Candidate second) {
        int order = first.metadata().getVersion().compareTo(second.metadata().getVersion());
        if (order == 0) {
            order = Integer.compare(second.source().depth(), first.source().depth());
        }
        return order >= 0 ? first : second;
    }

    private static Set<Path> findSources() throws IOException {
        Set<Path> files = new LinkedHashSet<>();
        addDirectory(files, FMLPaths.MODSDIR.get());
        if (!FMLEnvironment.production) {
            addClasspath(files);
        }

        for (String location : System.getProperty(ADDITIONAL_MODS_PROPERTY, "").split(",")) {
            if (!location.isBlank()) {
                Path path = Path.of(location.trim());
                if (Files.isDirectory(path)) {
                    addDirectory(files, path);
                } else {
                    files.add(path.toAbsolutePath().normalize());
                }
            }
        }

        files.removeAll(ModDirTransformerDiscoverer.allExcluded());
        files.removeIf(path -> !Files.isRegularFile(path) || !StringUtils.toLowerCase(path.getFileName().toString())
                .endsWith(".jar"));
        return files;
    }

    private static void addDirectory(Set<Path> files, Path directory) throws IOException {
        try (var paths = Files.list(directory)) {
            paths.map(path -> path.toAbsolutePath().normalize())
                    .sorted(Comparator.comparing(path -> StringUtils.toLowerCase(path.getFileName().toString())))
                    .forEach(files::add);
        }
    }

    private static void addClasspath(Set<Path> files) throws IOException {
        var claimed = Arrays.stream(System.getProperty("legacyClassPath", "").split(File.pathSeparator))
                .map(Path::of)
                .map(path -> path.toAbsolutePath().normalize())
                .collect(Collectors.toSet());

        var resources = ClassLoader.getSystemClassLoader().getResources(ConnectorUtil.FABRIC_MOD_JSON);
        while (resources.hasMoreElements()) {
            var url = resources.nextElement();
            Path path = ClasspathLocatorUtils.findJarPathFor(ConnectorUtil.FABRIC_MOD_JSON,
                    ConnectorUtil.FABRIC_MOD_JSON, url).toAbsolutePath().normalize();
            if (!claimed.contains(path)) {
                files.add(path);
            }
        }
    }
}
