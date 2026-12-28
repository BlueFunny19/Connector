package org.sinytra.connector.locator;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.Attributes;

import cpw.mods.jarhandling.JarContents;
import cpw.mods.jarhandling.SecureJar;
import net.fabricmc.loader.impl.FMLModMetadata;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import org.apache.maven.artifact.versioning.DefaultArtifactVersion;

import net.neoforged.fml.loading.moddiscovery.readers.JarModsDotTomlModFileReader;
import net.neoforged.neoforgespi.locating.IDiscoveryPipeline;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.locating.ModFileDiscoveryAttributes;

import org.sinytra.connector.locator.FabricModsDiscoverer.Candidate;
import org.sinytra.connector.locator.FabricModsDiscoverer.Source;
import org.sinytra.connector.transformer.jar.ModJarMetadata;
import org.sinytra.connector.transformer.transform.FabricMetadataTransformer;

/**
 * FML registration is irreversible. Keep the files open while their Fabric parents compete,
 * and hand only the surviving libraries to the discovery pipeline.
 */
final class NestedLibraries implements AutoCloseable {
    private final IDiscoveryPipeline pipeline;
    private final ModFileDiscoveryAttributes attributes;
    private final Set<String> installed;
    private final Set<String> nativeIds = new HashSet<>();
    private final Set<String> bootModules;
    private final List<IModFile> installedLibraries;
    private final Map<String, List<IModFile>> modules = new LinkedHashMap<>();
    private final Set<IModFile> superseded = new HashSet<>();
    private final Set<String> plugins = new HashSet<>();
    private final Map<Source, ModJarMetadata> sources = new LinkedHashMap<>();
    private final Map<Path, IModFile> unclaimed = new LinkedHashMap<>();
    private final Map<String, NestedMod> mods = new LinkedHashMap<>();
    private final Map<Path, IModFile> libraries = new LinkedHashMap<>();

    NestedLibraries(IDiscoveryPipeline pipeline, ModFileDiscoveryAttributes attributes, List<IModFile> files,
            Set<String> bootModules) {
        this.pipeline = pipeline;
        this.attributes = attributes;
        this.installed = providers(files).keySet();
        for (var file : files) {
            file.getModInfos().forEach(mod -> this.nativeIds.add(mod.getModId()));
        }
        this.installedLibraries = files.stream().filter(file -> file.getModInfos().isEmpty()).toList();
        this.bootModules = bootModules;
    }

    boolean isInstalled(String id) {
        return this.installed.contains(id);
    }

    boolean isPlugin(String id) {
        return this.plugins.contains(id);
    }

    Set<IModFile> superseded() {
        return this.superseded;
    }

    static Map<String, String> providers(Collection<IModFile> files) {
        var providers = new LinkedHashMap<String, String>();
        for (var file : files) {
            for (var mod : file.getModInfos()) {
                String id = mod.getModId();
                providers.put(id, id);
                for (String alias : FMLModMetadata.getProviderAliases(mod)) {
                    providers.putIfAbsent(alias, id);
                    providers.putIfAbsent(FabricMetadataTransformer.normalizeModId(alias), id);
                }
            }
        }
        return providers;
    }

    void add(Source source, ModJarMetadata metadata) {
        this.sources.put(source, metadata);
    }

    Set<String> select(Map<String, Candidate> parents) throws IOException {
        this.mods.clear();
        this.libraries.clear();
        this.modules.clear();
        this.plugins.clear();
        this.superseded.clear();
        this.installedLibraries.forEach(this::indexLibrary);
        for (var entry : this.sources.entrySet()) {
            Source source = entry.getKey();
            if (!source.hasActiveParent(parents)) {
                continue;
            }

            Path path = source.path();
            IModFile file = this.unclaimed.get(path);
            if (file == null) {
                file = read(path, entry.getValue());
                this.unclaimed.put(path, file);
            }

            if (file.getModInfos().isEmpty()) {
                this.libraries.put(path, file);
                continue;
            }

            // FML chooses an entire multi-mod jar by the first mod's ID and resolved version.
            String id = file.getModInfos().getFirst().getModId();
            // An installed native provider can replace a Fabric mod, not another native mod's real ID.
            if (!this.nativeIds.contains(id)) {
                this.mods.merge(id, new NestedMod(file, source), NestedMod::prefer);
            }
        }
        this.libraries.values().forEach(this::indexLibrary);
        return providers(this.mods.values().stream().map(NestedMod::file).toList()).keySet();
    }

    private void indexLibrary(IModFile file) {
        this.modules.computeIfAbsent(file.getSecureJar().name(), key -> new ArrayList<>()).add(file);
    }

    // Recompute replacements with each parent selection, before expanding or registering its children.
    boolean preferInstalled(Candidate candidate) {
        String module = candidate.libraryModule();
        if (module != null && this.bootModules.contains(module)) {
            return true;
        }

        var matches = this.modules.getOrDefault(candidate.id(), List.of());
        if (module != null && !module.equals(candidate.id()) && this.modules.containsKey(module)) {
            matches = new ArrayList<>(matches);
            matches.addAll(this.modules.get(module));
        }
        if (matches.isEmpty()) {
            return false;
        }

        String version = module != null
                ? candidate.libraryVersion()
                : candidate.metadata().getVersion().getFriendlyString();
        if (version == null) {
            return true;
        }
        var proposed = new DefaultArtifactVersion(version);
        boolean plugin = false;
        for (var file : matches) {
            var manifest = file.getSecureJar().moduleDataProvider().getManifest();
            String existing = manifest.getMainAttributes().getValue(Attributes.Name.IMPLEMENTATION_VERSION);
            if (existing != null && new DefaultArtifactVersion(existing).compareTo(proposed) >= 0) {
                return true;
            }
            plugin |= file.getType() == IModFile.Type.LIBRARY;
        }

        if (plugin) {
            if (module == null) {
                return true;
            }
            // A plugin dependency must stay visible to its native language loader.
            this.plugins.add(candidate.id());
        } else {
            this.superseded.addAll(matches);
        }
        return false;
    }

    private IModFile read(Path path, ModJarMetadata metadata) throws IOException {
        if (!metadata.neoForge()) {
            return IModFile.create(SecureJar.from(path), JarModsDotTomlModFileReader::manifestParser,
                    IModFile.Type.GAMELIBRARY, this.attributes);
        }

        var file = this.pipeline.readModFile(JarContents.of(path), this.attributes);
        if (file == null) {
            throw new IOException("No NeoForge reader recognized nested mod " + path);
        }
        return file;
    }

    // This list is local to Connector. No file is handed to FML until the solver accepts its parent.
    Map<IModFile, Source> stage(List<IModFile> files) {
        Map<IModFile, Source> origins = new LinkedHashMap<>();
        this.mods.values().forEach(mod -> origins.put(mod.file(), mod.source()));
        files.addAll(origins.keySet());
        return origins;
    }

    void register(List<IModFile> files, Set<String> selected) {
        for (var source : this.sources.keySet()) {
            if (!selected.contains(source.origin().getParentModId())) {
                continue;
            }
            var file = this.libraries.remove(source.path());
            if (file != null && !this.superseded.contains(file) && this.pipeline.addModFile(file)) {
                this.unclaimed.remove(source.path());
                files.add(file);
            }
        }

        for (var entry : this.mods.entrySet()) {
            var mod = entry.getValue();
            if (selected.contains(entry.getKey()) && this.pipeline.addModFile(mod.file())) {
                this.unclaimed.remove(mod.source().path());
                FabricLoaderImpl.INSTANCE.registerModOrigin(mod.file(), mod.source().origin());
            } else {
                files.remove(mod.file());
            }
        }
    }

    @Override
    public void close() throws IOException {
        for (var file : this.unclaimed.values()) {
            file.getSecureJar().close();
        }
    }

    private record NestedMod(IModFile file, Source source) {
        NestedMod prefer(NestedMod other) {
            var version = file.getModInfos().getFirst().getVersion();
            var previous = other.file().getModInfos().getFirst().getVersion();
            int order = version.compareTo(previous);
            if (order == 0) {
                order = Integer.compare(other.source().depth(), source.depth());
            }
            return order >= 0 ? this : other;
        }
    }
}
