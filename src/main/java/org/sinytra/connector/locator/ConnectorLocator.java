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
import java.util.stream.Collectors;

import com.google.common.collect.ImmutableMultimap;
import com.mojang.logging.LogUtils;
import cpw.mods.jarhandling.JarContentsBuilder;
import cpw.mods.jarhandling.SecureJar;
import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.api.IModuleLayerManager;
import net.fabricmc.loader.api.metadata.ModOrigin;
import net.fabricmc.loader.impl.FabricLoaderImpl;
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
import org.sinytra.connector.transformer.DependencyConfiguration;
import org.sinytra.connector.transformer.jar.JarTransformer;
import org.sinytra.connector.transformer.jar.JarTransformer.TransformableJar;
import org.sinytra.connector.transformer.jar.JarTransformer.TransformedFabricModPath;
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

        var attributes = ModFileDiscoveryAttributes.DEFAULT.withDependencyLocator(this);
        try (var nested = new NestedLibraries(pipeline, attributes, files, bootModules())) {
            var scan = FabricModsDiscoverer.scan(ConnectorUtil.CONNECTOR_FOLDER.resolve("temp"), nested);
            loadCandidates(scan, nested, files, pipeline);
        }
    }

    private static Map<String, String> providers(List<IModFile> files,
            Collection<FabricModsDiscoverer.Candidate> candidates) {
        var providers = NestedLibraries.providers(files);
        for (var candidate : candidates) {
            String id = candidate.id();
            providers.put(id, id);
            providers.put(candidate.metadata().getId(), id);
            candidate.metadata().getProvides().forEach(alias -> providers.putIfAbsent(alias, id));
        }

        return providers;
    }

    private void loadCandidates(FabricModsDiscoverer.Result scan, NestedLibraries nested, List<IModFile> files,
            IDiscoveryPipeline pipeline) throws IOException {
        var candidates = scan.mods();
        var nativeOrigins = nested.stage(files);
        var providers = providers(files, candidates);
        // An optional parent without a required dependency can never supply a native child.
        // Drop only those proven absences before real IDs mask alternate providers.
        if (nativeOrigins.values().stream().anyMatch(source -> source.depth() > 1)) {
            var dependencies = new DependencyConfiguration(providers.keySet(),
                    ConnectorConfig.INSTANCE.get().globalModAliases().asMap());
            var missing = DependencyResolver.missingParents(scan, dependencies);
            if (files.removeIf(file -> nativeOrigins.containsKey(file)
                    && missing.contains(nativeOrigins.get(file).origin().getParentModId()))) {
                providers = providers(files, candidates);
            }
        }
        var environment = new ConnectorTransformerEnvironment(files, providers);
        // Register only the replacements used by the resolver. Registering a real mod ID as
        // another mod's alias would make Fabric reject both as duplicate providers.
        var aliases = ImmutableMultimap.<String, String>builder();
        for (var entry : environment.getDependencyConfiguration().activeAliases().entrySet()) {
            aliases.put(providers.get(entry.getValue()), entry.getKey());
        }
        FabricLoaderImpl.INSTANCE.aliasMods(aliases.build());

        if (candidates.isEmpty()) {
            return;
        }

        var transformer = new JarTransformer(environment);
        Map<String, TransformableJar> jars = new LinkedHashMap<>();
        Map<String, ModOrigin> origins = new HashMap<>();
        Set<Path> pluginLibraries = new HashSet<>();

        for (var candidate : candidates) {
            var source = candidate.source();
            var jar = transformer.readTransformableJar(source.path(), source.nested(), candidate.metadata());
            if (nested.isPlugin(candidate.id())) {
                pluginLibraries.add(jar.modPath().path());
            }

            jars.put(candidate.id(), jar);
            origins.put(candidate.id(), source.origin());
        }

        var selected = DependencyResolver.resolveDependencies(jars, origins, files, nativeOrigins, scan.disabled());
        nested.register(files, selected.ids());
        List<Path> libraries = files.stream()
                .map(file -> file.getSecureJar().getRootPath())
                .toList();
        var transformed = transformer.transform(selected.jars(), libraries);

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
        var safePaths = SplitPackageMerger.mergeSplitPackages(paths, files, nested.superseded(), pluginLibraries);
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

    private static Set<String> bootModules() {
        return Launcher.INSTANCE.findLayerManager()
                .flatMap(manager -> manager.getLayer(IModuleLayerManager.Layer.BOOT))
                .stream()
                .flatMap(layer -> layer.modules().stream())
                .map(Module::getName)
                .collect(Collectors.toSet());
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
