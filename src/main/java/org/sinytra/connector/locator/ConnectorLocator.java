package org.sinytra.connector.locator;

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
import java.util.jar.Attributes;
import java.util.stream.Collectors;

import com.google.common.collect.ImmutableMultimap;
import com.mojang.logging.LogUtils;
import cpw.mods.jarhandling.JarContents;
import cpw.mods.jarhandling.JarContentsBuilder;
import cpw.mods.jarhandling.JarMetadata;
import cpw.mods.jarhandling.SecureJar;
import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.api.IModuleLayerManager;
import net.fabricmc.loader.api.metadata.ModOrigin;
import net.fabricmc.loader.impl.FMLModMetadata;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import org.apache.maven.artifact.versioning.DefaultArtifactVersion;
import org.slf4j.Logger;

import net.neoforged.fml.ModLoadingException;
import net.neoforged.fml.loading.moddiscovery.ModJarMetadata;
import net.neoforged.fml.loading.moddiscovery.locators.JarInJarDependencyLocator;
import net.neoforged.fml.loading.moddiscovery.readers.JarModsDotTomlModFileReader;
import net.neoforged.fml.loading.progress.StartupNotificationManager;
import net.neoforged.neoforgespi.locating.IDependencyLocator;
import net.neoforged.neoforgespi.locating.IDiscoveryPipeline;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.locating.IncompatibleFileReporting;
import net.neoforged.neoforgespi.locating.ModFileDiscoveryAttributes;

import org.sinytra.connector.ConnectorEarlyLoader;
import org.sinytra.connector.locator.filter.ForgeModPackageFilter;
import org.sinytra.connector.locator.filter.SplitPackageMerger;
import org.sinytra.connector.locator.transform.ConnectorTransformerEnvironment;
import org.sinytra.connector.transformer.jar.JarTransformer;
import org.sinytra.connector.transformer.jar.JarTransformer.TransformableJar;
import org.sinytra.connector.transformer.jar.JarTransformer.TransformedFabricModPath;
import org.sinytra.connector.transformer.transform.FabricMetadataTransformer;
import org.sinytra.connector.util.ConnectorConfig;
import org.sinytra.connector.util.ConnectorUtil;
import org.sinytra.connector.util.PriorityModLoadingException;

public class ConnectorLocator implements IDependencyLocator {

    private static final Logger LOGGER = LogUtils.getLogger();

    @Override
    public int getPriority() {
        return LOWEST_SYSTEM_PRIORITY;
    }

    @Override
    public void scanMods(List<IModFile> loadedMods, IDiscoveryPipeline pipeline) {
        if (ConnectorEarlyLoader.hasEncounteredException()) {
            LOGGER.error("Skipping mod scan due to previously encountered error");
            return;
        }

        try {
            FabricLoaderImpl.INSTANCE.ignoreMods(ConnectorConfig.INSTANCE.get().hiddenMods());

            locateFabricMods(loadedMods, pipeline);
        } catch (PriorityModLoadingException e) {
            throw e;
        } catch (ModLoadingException e) {
            // Let these pass through
            ConnectorEarlyLoader.addGenericLoadingException(e.getIssues());
        } catch (Throwable t) {
            // Rethrow other exceptions
            StartupNotificationManager.addModMessage("CONNECTOR LOCATOR ERROR");
            LOGGER.error("Connector locator error", t);
            ConnectorEarlyLoader.addGenericLoadingException(
                    ConnectorEarlyLoader.createGenericLoadingIssue(t, "Fabric mod discovery failed"));
        } finally {
            // Handle forge mod split packages
            ForgeModPackageFilter.filterPackages(loadedMods);

            // Whatever happens load connector itself anyway.
            // This way if there are dependency errors or others above the game is still able to display the correct
            // error messages
            try {
                loadEmbeddedJars(pipeline);
            } catch (Throwable t) {
                // Rethrow any exception encountered
                StartupNotificationManager.addModMessage("CONNECTOR EMBEDDED LOCATOR ERROR");
                LOGGER.error("Connector embedded locator error", t);
                ConnectorEarlyLoader.addGenericLoadingException(
                        ConnectorEarlyLoader.createGenericLoadingIssue(t, "Connector embedded mod discovery failed"));
            }
        }
    }

    private void locateFabricMods(List<IModFile> discoveredMods, IDiscoveryPipeline pipeline) throws IOException {
        List<IModFile> files = new ArrayList<>();
        for (IModFile file : discoveredMods) {
            var info = file.getModFileInfo();
            if (info == null) {
                continue;
            }
            if (info.getFileProperties().containsKey(
                    org.sinytra.connector.transformer.jar.ModJarMetadata.PLACEHOLDER)) {
                // FML already claimed this jar. Give its transformed copy precedence in UniqueModListBuilder.
                info.getMods().forEach(mod -> mod.getVersion().parseVersion("0.0"));
                continue;
            }
            files.add(file);
        }

        Set<String> nativeIds = nativeIds(files);
        var scan = FabricModsDiscoverer.scan(nativeIds, ConnectorUtil.CONNECTOR_FOLDER.resolve("temp"));
        addNestedLibraries(scan, files, nativeIds, pipeline);

        var candidates = scan.mods().stream()
                .filter(candidate -> !nativeIds.contains(candidate.id()))
                .toList();
        Set<String> knownMods = new HashSet<>(nativeIds);
        for (var candidate : candidates) {
            knownMods.add(candidate.id());
            knownMods.add(candidate.metadata().getId());
            knownMods.addAll(candidate.metadata().getProvides());
        }

        var environment = new ConnectorTransformerEnvironment(files, knownMods);
        // Register only the replacements used by the resolver. Registering a real mod ID as
        // another mod's alias would make Fabric reject both as duplicate providers.
        var aliases = ImmutableMultimap.<String, String>builder();
        environment.getDependencyConfiguration().activeAliases()
                .forEach((alias, provider) -> aliases.put(FabricMetadataTransformer.normalizeModId(provider), alias));
        FabricLoaderImpl.INSTANCE.aliasMods(aliases.build());

        if (candidates.isEmpty()) {
            return;
        }

        var transformer = new JarTransformer(environment);
        Map<String, TransformableJar> jars = new LinkedHashMap<>();
        Map<String, ModOrigin> origins = new HashMap<>();
        Set<IModFile> superseded = new HashSet<>();
        Set<Path> pluginLibraries = new HashSet<>();
        Set<String> bootModules = bootModules();

        for (var candidate : candidates) {
            var source = candidate.source();
            var jar = transformer.cacheTransformableJar(source.path(), source.nested(), candidate.metadata());
            if (preferInstalledLibrary(jar, files, bootModules, superseded, pluginLibraries)) {
                continue;
            }

            jars.put(candidate.id(), jar);
            origins.put(candidate.id(), source.origin());
        }

        var selected = DependencyResolver.resolveDependencies(jars, origins, files, scan.disabled());
        List<Path> libraries = files.stream()
                .map(file -> file.getSecureJar().getRootPath())
                .toList();
        var transformed = transformer.transform(selected, libraries);

        var failing = transformed.stream()
                .filter(jar -> jar.auditTrail() != null && jar.auditTrail().hasFailingMixins())
                .toList();
        if (!failing.isEmpty()) {
            MixinTransformSafeguard.trigger(failing);
        }
        if (ConnectorEarlyLoader.hasEncounteredException()) {
            return;
        }

        var paths = transformed.stream().map(TransformedFabricModPath::output).toList();
        var safePaths = SplitPackageMerger.mergeSplitPackages(paths, files, superseded, pluginLibraries);
        for (var path : safePaths) {
            String id = path.metadata().modMetadata().getId();
            IModFile file = createConnectorModFile(path);
            if (pipeline.addModFile(file)) {
                FabricLoaderImpl.INSTANCE.registerModOrigin(file, origins.get(id));
            }
        }

        Path generated = environment.getGeneratedJarPath();
        if (!transformed.isEmpty() && Files.isRegularFile(generated)) {
            pipeline.addPath(generated, ModFileDiscoveryAttributes.DEFAULT, IncompatibleFileReporting.ERROR);
        }
    }

    private static Set<String> nativeIds(Collection<IModFile> files) {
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

    private void addNestedLibraries(FabricModsDiscoverer.Result scan, List<IModFile> files, Set<String> nativeIds,
            IDiscoveryPipeline pipeline) throws IOException {
        var attributes = ModFileDiscoveryAttributes.DEFAULT.withDependencyLocator(this);
        Map<String, NestedMod> selected = new LinkedHashMap<>();

        for (var entry : scan.nativeJars().entrySet()) {
            var source = entry.getKey();
            Path path = source.path();
            if (!entry.getValue().neoForge()) {
                var library = IModFile.create(SecureJar.from(path), JarModsDotTomlModFileReader::manifestParser,
                        IModFile.Type.GAMELIBRARY, attributes);
                if (pipeline.addModFile(library)) {
                    files.add(library);
                }
                continue;
            }

            // Use FML's resolved version, including manifest substitutions. Like FML, select
            // multi-mod jars as a unit using their first mod ID, never a provided Fabric alias.
            var file = pipeline.readModFile(JarContents.of(path), attributes);
            if (file == null) {
                throw new IOException("No NeoForge reader recognized nested mod " + path);
            }
            if (file.getModInfos().isEmpty()) {
                if (pipeline.addModFile(file)) {
                    files.add(file);
                }
                continue;
            }

            String id = file.getModInfos().getFirst().getModId();
            var existing = selected.get(id);
            var candidate = new NestedMod(file, source);
            if (nativeIds.contains(id) || existing != null && !candidate.preferredTo(existing)) {
                file.getSecureJar().close();
                continue;
            }

            if (existing != null) {
                existing.file().getSecureJar().close();
            }
            selected.put(id, candidate);
        }

        for (var mod : selected.values()) {
            if (pipeline.addModFile(mod.file())) {
                FabricLoaderImpl.INSTANCE.registerModOrigin(mod.file(), mod.source().origin());
                files.add(mod.file());
                nativeIds.addAll(nativeIds(List.of(mod.file())));
            }
        }
    }

    private record NestedMod(IModFile file, FabricModsDiscoverer.Source source) {
        boolean preferredTo(NestedMod other) {
            var version = file.getModInfos().getFirst().getVersion();
            var previous = other.file().getModInfos().getFirst().getVersion();
            int order = version.compareTo(previous);
            return order > 0 || order == 0 && source.depth() < other.source().depth();
        }
    }

    private static Set<String> bootModules() {
        return Launcher.INSTANCE.findLayerManager()
                .flatMap(manager -> manager.getLayer(IModuleLayerManager.Layer.BOOT))
                .stream()
                .flatMap(layer -> layer.modules().stream())
                .map(Module::getName)
                .collect(Collectors.toSet());
    }

    private static boolean preferInstalledLibrary(TransformableJar jar, List<IModFile> files,
            Set<String> bootModules, Set<IModFile> superseded, Set<Path> pluginLibraries) throws IOException {
        var metadata = jar.modPath().metadata();
        var mod = metadata.modMetadata();
        String moduleName;
        if (metadata.generated()) {
            // Only Java libraries keep their module identity. Reading a full descriptor from
            // a Fabric mod can fail on packages that will be removed during transformation.
            try (var contents = JarContents.of(jar.input().toPath())) {
                moduleName = JarMetadata.from(contents).name();
            }
            if (bootModules.contains(moduleName)) {
                return true;
            }
        } else {
            moduleName = mod.getId();
        }

        List<IModFile> matches = files.stream()
                .filter(file -> file.getModInfos().isEmpty())
                .filter(file -> file.getSecureJar().name().equals(mod.getId())
                        || file.getSecureJar().name().equals(moduleName))
                .toList();
        if (matches.isEmpty()) {
            return false;
        }

        // FML 4 uses the manifest version when choosing between libraries with the same module name.
        String version = metadata.generated()
                ? metadata.manifestAttributes().getValue(Attributes.Name.IMPLEMENTATION_VERSION)
                : mod.getVersion().getFriendlyString();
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
            if (!metadata.generated()) {
                return true;
            }
            // Replacing a plugin dependency in the game layer would hide it from its native language loader.
            pluginLibraries.add(jar.modPath().path());
        } else {
            superseded.addAll(matches);
        }
        return false;
    }

    private IModFile createConnectorModFile(SplitPackageMerger.FilteredModPath modPath) {
        var attributes = ModFileDiscoveryAttributes.DEFAULT.withDependencyLocator(this);
        var contents = new JarContentsBuilder().paths(modPath.paths()).pathFilter(modPath.filter()).build();
        if (modPath.type() != IModFile.Type.MOD) {
            return IModFile.create(SecureJar.from(contents), JarModsDotTomlModFileReader::manifestParser,
                    modPath.type(), attributes);
        }

        var module = new ModJarMetadata(contents);
        var jar = SecureJar.from(contents, module);
        var metadata = (ConnectorFabricModMetadata) modPath.metadata().modMetadata();
        var modFile = IModFile.create(jar, file -> FabricModMetadataParser.createForgeMetadata(file, metadata,
                modPath.metadata().visibleMixinConfigs()), attributes);
        module.setModFile(modFile);
        return modFile;
    }

    private static void loadEmbeddedJars(IDiscoveryPipeline pipeline) throws Exception {
        SecureJar secureJar = SecureJar
                .from(Path.of(ConnectorLocator.class.getProtectionDomain().getCodeSource().getLocation().toURI()));
        IModFile modFile = IModFile.create(secureJar, JarModsDotTomlModFileReader::manifestParser);
        new JarInJarDependencyLocator().scanMods(List.of(modFile), pipeline);
    }
}
