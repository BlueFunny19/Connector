package org.sinytra.connector.locator;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import cpw.mods.jarhandling.JarContents;
import cpw.mods.jarhandling.SecureJar;
import net.fabricmc.loader.impl.FMLModMetadata;
import net.fabricmc.loader.impl.FabricLoaderImpl;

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
    private final Map<Source, ModJarMetadata> sources = new LinkedHashMap<>();
    private final Map<Path, IModFile> unclaimed = new LinkedHashMap<>();
    private final Map<String, NestedMod> mods = new LinkedHashMap<>();
    private final Map<Path, IModFile> libraries = new LinkedHashMap<>();

    NestedLibraries(IDiscoveryPipeline pipeline, ModFileDiscoveryAttributes attributes, Set<String> installed) {
        this.pipeline = pipeline;
        this.attributes = attributes;
        this.installed = installed;
    }

    static Set<String> providedIds(Collection<IModFile> files) {
        var ids = new HashSet<String>();
        for (var file : files) {
            for (var mod : file.getModInfos()) {
                ids.add(mod.getModId());
                for (String alias : FMLModMetadata.getProviderAliases(mod)) {
                    ids.add(alias);
                    ids.add(FabricMetadataTransformer.normalizeModId(alias));
                }
            }
        }
        return ids;
    }

    void add(Source source, ModJarMetadata metadata) {
        this.sources.put(source, metadata);
    }

    Set<String> select(Map<String, Candidate> parents) throws IOException {
        this.mods.clear();
        this.libraries.clear();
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
            if (!this.installed.contains(id)) {
                this.mods.merge(id, new NestedMod(file, source), NestedMod::prefer);
            }
        }
        return providedIds(this.mods.values().stream().map(NestedMod::file).toList());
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

    void register(List<IModFile> files) {
        for (var library : this.libraries.entrySet()) {
            if (this.pipeline.addModFile(library.getValue())) {
                this.unclaimed.remove(library.getKey());
                files.add(library.getValue());
            }
        }

        for (var mod : this.mods.values()) {
            if (this.pipeline.addModFile(mod.file())) {
                this.unclaimed.remove(mod.source().path());
                FabricLoaderImpl.INSTANCE.registerModOrigin(mod.file(), mod.source().origin());
                files.add(mod.file());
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
