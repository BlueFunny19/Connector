package org.sinytra.connector.locator;

import static org.sinytra.connector.locator.ConnectorLocator.stub;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.jar.Attributes;

import com.mojang.logging.LogUtils;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.impl.metadata.LoaderModMetadata;
import org.apache.maven.artifact.versioning.ArtifactVersion;
import org.apache.maven.artifact.versioning.DefaultArtifactVersion;
import org.apache.maven.artifact.versioning.VersionRange;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import net.neoforged.fml.jarmoduleinfo.JarModuleInfo;
import net.neoforged.fml.loading.LogMarkers;
import net.neoforged.fml.loading.moddiscovery.locators.JarInJarDependencyLocator;
import net.neoforged.jarjar.metadata.ContainedJarIdentifier;
import net.neoforged.jarjar.metadata.ContainedJarMetadata;
import net.neoforged.jarjar.metadata.Metadata;
import net.neoforged.jarjar.metadata.MetadataIOHandler;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.locating.IModFile.Type;

import org.sinytra.connector.locator.ConnectorLocator.Candidates;
import org.sinytra.connector.locator.ConnectorModFileReader.StubModFileInfo;
import org.sinytra.connector.transformer.jar.FabricCandidateSelection;
import org.sinytra.connector.transformer.jar.MetadataReader;

final class NativeLibrarySelection {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String JARJAR_METADATA = "META-INF/jarjar/metadata.json";

    private final Map<ContainedJarIdentifier, Group> byArtifact = new HashMap<>();
    private final Map<String, Set<Group>> byFabricId = new HashMap<>();
    private final Map<String, Set<Group>> byModule = new HashMap<>();
    private final Map<IModFile, Match> matches = new HashMap<>();

    static Candidates select(List<IModFile> stubs, List<IModFile> nativeFiles, List<IModFile> dependencySources,
            Collection<String> nativeIds, EnvType side) throws IOException {
        List<IModFile> active = stubs.stream().filter(file -> loadsOnSide(file, side)).toList();
        var selection = new NativeLibrarySelection();
        return selection.selectActive(active, nativeFiles, dependencySources, nativeIds, side);
    }

    private Candidates selectActive(List<IModFile> active, List<IModFile> nativeFiles, List<IModFile> dependencySources,
            Collection<String> nativeIds, EnvType side) throws IOException {
        List<IModFile> generated = active.stream().filter(file -> stub(file).nativeLibrary()
                || MetadataReader.isGeneratedLibraryJarMetadata(file.getContents().getManifest(),
                        stub(file).metadata()))
                .toList();
        if (generated.isEmpty()) {
            return new Candidates(selectFabric(active, side, nativeIds), Set.of(), Set.of());
        }

        var declarations = new HashMap<IModFile, List<ContainedJarMetadata>>();
        var moduleGroups = new HashMap<String, Group>();
        for (IModFile file : nativeFiles) {
            if (file.getType() != Type.MOD) {
                addNativeCopy(file, null, declarations, moduleGroups);
            }
        }
        for (IModFile file : generated) {
            if (stub(file).nativeLibrary()) {
                addNativeCopy(file, stub(file), declarations, moduleGroups);
            }
        }

        if (!byArtifact.isEmpty()) {
            // The parent on a selected file identifies the source of its bytes, not every requester.
            // FML has already resolved JarJar; recover the ranges from all active native sources.
            Set<IModFile> sources = new LinkedHashSet<>(nativeFiles);
            sources.addAll(dependencySources);
            sources.addAll(active);
            sources.addAll(declarations.keySet());
            for (IModFile source : sources) {
                if (!loadsOnSide(source, side)) {
                    continue;
                }
                for (ContainedJarMetadata entry : declarations(source, declarations)) {
                    Group group = byArtifact.get(entry.identifier());
                    if (group != null) {
                        group.ranges.add(entry.version().range());
                    }
                }
            }
        }

        Set<IModFile> incompatible = new HashSet<>();
        for (IModFile file : generated) {
            if (matches.containsKey(file)) {
                continue;
            }
            LoaderModMetadata metadata = stub(file).metadata();
            Group group = findGroup(file, metadata.getId());
            if (group != null) {
                var version = new DefaultArtifactVersion(metadata.getVersion().getFriendlyString());
                if (group.ranges.stream().allMatch(range -> accepts(range, version))) {
                    matches.put(file, new Match(group, version));
                } else {
                    incompatible.add(file);
                    LOGGER.info(LogMarkers.SCAN, "Keeping native library ranges {} instead of {}", group.ranges,
                            file.getFilePath());
                }
            }
        }

        // Reject incompatible copies before Fabric selects by ID so a compatible lower version can still win.
        List<IModFile> eligible = incompatible.isEmpty()
                ? active
                : active.stream().filter(file -> !incompatible.contains(file)).toList();
        return reconcile(selectFabric(eligible, side, nativeIds));
    }

    private void addNativeCopy(IModFile file, @Nullable StubModFileInfo staged,
            Map<IModFile, List<ContainedJarMetadata>> declarations, Map<String, Group> moduleGroups)
            throws IOException {
        JarModuleInfo module = JarModuleInfo.from(file.getContents());
        ContainedJarMetadata entry = selectedDeclaration(file, declarations);
        Group group;
        ArtifactVersion version;
        if (entry == null) {
            group = moduleGroups.computeIfAbsent(module.name(), _ -> new Group());
            String implementationVersion = file.getContents().getManifest().getMainAttributes()
                    .getValue(Attributes.Name.IMPLEMENTATION_VERSION);
            String fallbackVersion = implementationVersion != null ? implementationVersion : module.version();
            version = new DefaultArtifactVersion(staged != null
                    ? staged.metadata().getVersion().getFriendlyString()
                    : fallbackVersion == null ? "0.0" : fallbackVersion);
        } else {
            group = byArtifact.computeIfAbsent(entry.identifier(), _ -> new Group());
            version = entry.version().artifactVersion();
            byFabricId.computeIfAbsent(generatedId(entry.identifier()), _ -> new HashSet<>()).add(group);
        }
        byModule.computeIfAbsent(module.name(), _ -> new HashSet<>()).add(group);
        group.nativeCopies.add(new NativeCopy(file, version, staged != null));
        group.pluginLibrary |= staged != null || file.getType() == Type.LIBRARY;
        if (staged != null) {
            byFabricId.computeIfAbsent(staged.metadata().getId(), _ -> new HashSet<>()).add(group);
            matches.put(file, new Match(group, version));
        }
    }

    private @Nullable Group findGroup(IModFile file, String fabricId) {
        Group group = unique(byFabricId.get(fabricId));
        if (group != null) {
            return group;
        }

        Group artifact = null;
        for (var entry : byArtifact.entrySet()) {
            ContainedJarIdentifier id = entry.getKey();
            String pom = "META-INF/maven/" + id.group() + "/" + id.artifact() + "/pom.properties";
            if (file.getContents().containsFile(pom)) {
                if (artifact != null) {
                    // A shaded jar can carry multiple POMs. None identifies the jar itself.
                    artifact = null;
                    break;
                }
                artifact = entry.getValue();
            }
        }
        return artifact != null ? artifact : unique(byModule.get(JarModuleInfo.from(file.getContents()).name()));
    }

    private Candidates reconcile(List<IModFile> selected) {
        Map<Group, IModFile> bestFabric = new HashMap<>();
        for (IModFile file : selected) {
            Match match = matches.get(file);
            if (match != null && !stub(file).nativeLibrary()) {
                bestFabric.merge(match.group(), file,
                        (first, second) -> matches.get(first).version().compareTo(matches.get(second).version()) >= 0
                                ? first
                                : second);
            }
        }

        List<IModFile> winners = new ArrayList<>(selected.size());
        Set<IModFile> pluginLibraries = new HashSet<>();
        Set<IModFile> replacedLibraries = new HashSet<>();
        Set<Group> handled = new HashSet<>();
        for (IModFile file : selected) {
            Match match = matches.get(file);
            if (match == null) {
                winners.add(file);
                continue;
            }
            Group group = match.group();
            if (!handled.add(group)) {
                continue;
            }

            NativeCopy incumbent = group.nativeCopies.getFirst();
            for (NativeCopy copy : group.nativeCopies) {
                int difference = copy.version().compareTo(incumbent.version());
                if (difference > 0 || difference == 0 && incumbent.staged() && !copy.staged()) {
                    incumbent = copy;
                }
            }
            IModFile fabric = bestFabric.get(group);
            if (fabric == null || incumbent.version().compareTo(matches.get(fabric).version()) >= 0) {
                if (fabric != null) {
                    LOGGER.info(LogMarkers.SCAN, "Keeping native library {} instead of {}", incumbent.file().getId(),
                            fabric.getFilePath());
                }
                if (incumbent.staged()) {
                    winners.add(incumbent.file());
                    pluginLibraries.add(incumbent.file());
                }
            } else {
                winners.add(fabric);
                if (group.pluginLibrary) {
                    pluginLibraries.add(fabric);
                }
                for (NativeCopy copy : group.nativeCopies) {
                    if (!copy.staged()) {
                        replacedLibraries.add(copy.file());
                    }
                }
            }
        }
        return new Candidates(winners, pluginLibraries, replacedLibraries);
    }

    private static List<IModFile> selectFabric(List<IModFile> active, EnvType side, Collection<String> nativeIds) {
        return FabricCandidateSelection.select(active, file -> stub(file).metadata(), ConnectorLocator::getNestingLevel,
                side, nativeIds);
    }

    private static boolean loadsOnSide(IModFile file, EnvType side) {
        for (IModFile owner = file; owner != null; owner = owner.getDiscoveryAttributes().parent()) {
            if (owner.getModFileInfo() instanceof StubModFileInfo info && !info.metadata().loadsInEnvironment(side)) {
                return false;
            }
        }
        return true;
    }

    private static List<ContainedJarMetadata> declarations(IModFile source,
            Map<IModFile, List<ContainedJarMetadata>> cache) throws IOException {
        List<ContainedJarMetadata> known = cache.get(source);
        if (known != null) {
            return known;
        }
        try (InputStream input = source.getContents().openFile(JARJAR_METADATA)) {
            List<ContainedJarMetadata> entries = input == null
                    ? List.of()
                    : MetadataIOHandler.fromStream(input).map(Metadata::jars).orElseGet(List::of);
            cache.put(source, entries);
            return entries;
        }
    }

    private static @Nullable ContainedJarMetadata selectedDeclaration(IModFile file,
            Map<IModFile, List<ContainedJarMetadata>> cache) throws IOException {
        IModFile parent = file.getDiscoveryAttributes().parent();
        if (parent == null) {
            return null;
        }
        String filename = file.getFileName();
        List<ContainedJarMetadata> named = declarations(parent, cache).stream()
                .filter(entry -> filename.equals(entry.path().substring(entry.path().lastIndexOf('/') + 1)))
                .toList();
        if (named.size() == 1
                && file.getDiscoveryAttributes().dependencyLocator() instanceof JarInJarDependencyLocator) {
            return named.getFirst();
        }
        // For coinciding filenames, match the actual extracted archive, not an arbitrary declaration.
        for (ContainedJarMetadata entry : named) {
            var resource = parent.getContents().get(entry.path());
            if (resource != null && resource.attributes().size() == Files.size(file.getFilePath())) {
                try (InputStream nested = resource.open();
                        InputStream selected = Files.newInputStream(file.getFilePath())) {
                    byte[] expected = new byte[8192];
                    byte[] actual = new byte[8192];
                    while (true) {
                        int count = nested.readNBytes(expected, 0, expected.length);
                        if (selected.readNBytes(actual, 0, count) != count
                                || Arrays.mismatch(expected, 0, count, actual, 0, count) >= 0) {
                            break;
                        }
                        if (count == 0) {
                            return entry;
                        }
                    }
                }
            }
        }
        return null;
    }

    private static boolean accepts(VersionRange range, ArtifactVersion version) {
        ArtifactVersion recommended = range.getRecommendedVersion();
        return recommended == null ? range.containsVersion(version) : recommended.compareTo(version) == 0;
    }

    private static String generatedId(ContainedJarIdentifier identifier) {
        String group = identifier.group();
        String coordinates = group.isEmpty() ? identifier.artifact() : group + "_" + identifier.artifact();
        return coordinates.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "_");
    }

    private static @Nullable Group unique(@Nullable Set<Group> groups) {
        return groups != null && groups.size() == 1 ? groups.iterator().next() : null;
    }

    private static final class Group {
        private final List<NativeCopy> nativeCopies = new ArrayList<>();
        private final Set<VersionRange> ranges = new LinkedHashSet<>();
        private boolean pluginLibrary;
    }

    private record Match(Group group, ArtifactVersion version) {
    }

    private record NativeCopy(IModFile file, ArtifactVersion version, boolean staged) {
    }
}
