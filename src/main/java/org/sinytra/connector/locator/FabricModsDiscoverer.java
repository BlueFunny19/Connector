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
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.stream.Collectors;

import com.mojang.logging.LogUtils;
import cpw.mods.jarhandling.JarContents;
import cpw.mods.jarhandling.JarMetadata;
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

    record Candidate(Source source, LoaderModMetadata metadata, @Nullable String libraryModule,
            @Nullable String libraryVersion) {
        static Candidate read(Source source) throws IOException {
            try (var jar = new JarFile(source.path().toFile(), false)) {
                var metadata = FabricJarReader.readMetadata(jar, DependencyResolver.VERSION_OVERRIDES,
                        DependencyResolver.DEPENDENCY_OVERRIDES.get(), null);
                var manifest = jar.getManifest();
                var attributes = manifest == null ? new Attributes() : manifest.getMainAttributes();
                if (!FabricJarReader.isGeneratedLibraryJarMetadata(attributes, metadata)) {
                    return new Candidate(source, metadata, null, null);
                }

                // Only generated Java libraries retain their original module identity.
                try (var contents = JarContents.of(source.path())) {
                    return new Candidate(source, metadata, JarMetadata.from(contents).name(),
                            attributes.getValue(Attributes.Name.IMPLEMENTATION_VERSION));
                }
            }
        }

        String id() {
            return FabricMetadataTransformer.normalizeModId(metadata.getId());
        }
    }

    record Result(Collection<Candidate> mods, List<Candidate> disabled) {
    }

    private FabricModsDiscoverer() {
    }

    static Result scan(Path directory, NestedLibraries libraries) throws IOException {
        List<Source> pending = new ArrayList<>();
        for (Path path : findSources()) {
            pending.add(new Source(path, new ModOriginImpl(List.of(path)), 0, null));
        }

        var environment = FabricLoader.getInstance().getEnvironmentType();
        Map<String, List<Candidate>> candidates = new LinkedHashMap<>();
        List<Candidate> disabled = new ArrayList<>();
        Set<Path> expanded = new HashSet<>();
        Map<String, Candidate> mods = new LinkedHashMap<>();

        while (!pending.isEmpty()) {
            for (var source : pending) {
                Path path = source.path();
                ModJarMetadata type = ModJarMetadata.read(path);
                if (!type.fabric()) {
                    if (source.nested()) {
                        libraries.add(source, type);
                    }
                    continue;
                }

                if (!source.nested()) {
                    ConnectorEarlyLoader.addConnectorModPath(path);
                }

                var candidate = Candidate.read(source);
                String id = candidate.id();
                if (ConnectorUtil.DISABLED_MODS.contains(id) || libraries.isInstalled(id)) {
                    LOGGER.debug(SCAN, "Skipping Fabric mod {} in {}", id, path);
                    continue;
                }

                if (!candidate.metadata().loadsInEnvironment(environment)) {
                    // Loader still checks the version of a disabled dependency, but never expands its children.
                    disabled.add(candidate);
                    continue;
                }

                candidates.computeIfAbsent(id, key -> new ArrayList<>()).add(candidate);
            }

            // Select the parent before expanding it. Otherwise children of an older copy could
            // be attached to a newer copy that never declared them.
            selectCandidates(candidates, mods, libraries);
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

        disabled.removeIf(candidate -> !candidate.source().hasActiveParent(mods));
        return new Result(mods.values(), disabled);
    }

    private static void selectCandidates(Map<String, List<Candidate>> candidates, Map<String, Candidate> selected,
            NestedLibraries libraries)
            throws IOException {
        // A nested upgrade can remove another upgrade and bring its previous parent back.
        // Keep the children of every expanded copy until their owners have settled.
        Set<Map<String, Candidate>> seen = new HashSet<>();
        var order = candidates.keySet().stream().sorted().toList();
        while (seen.add(Map.copyOf(selected))) {
            Set<String> nativeIds = libraries.select(selected);
            boolean changed = false;
            for (String id : order) {
                var winner = nativeIds.contains(id)
                        ? null
                        : candidates.get(id).stream()
                                .filter(candidate -> candidate.source().hasActiveParent(selected))
                                .reduce(FabricModsDiscoverer::prefer)
                                .orElse(null);
                if (winner != null && libraries.preferInstalled(winner)) {
                    winner = null;
                }

                var previous = selected.get(id);
                if (previous == winner) {
                    continue;
                }
                changed = true;
                if (winner == null) {
                    selected.remove(id);
                } else {
                    selected.put(id, winner);
                }
                // A displaced parent's libraries cannot displace the next parent in this round.
                if (previous != null) {
                    break;
                }
            }

            if (!changed) {
                return;
            }
        }
        throw new IOException("Cyclic version replacements between nested Fabric mods");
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
