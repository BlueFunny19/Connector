package org.sinytra.connector.locator;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.DataResult;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.impl.metadata.LoaderModMetadata;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import net.neoforged.fml.ModLoadingException;
import net.neoforged.fml.jarcontents.JarContents;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.fml.loading.moddiscovery.readers.JarModsDotTomlModFileReader;
import net.neoforged.fml.loading.progress.StartupNotificationManager;
import net.neoforged.neoforgespi.language.IModInfo;
import net.neoforged.neoforgespi.locating.*;
import net.neoforged.neoforgespi.locating.IModFile.Type;

import org.sinytra.connector.ConnectorEarlyLoader;
import org.sinytra.connector.locator.ConnectorModFileReader.StubModFileInfo;
import org.sinytra.connector.locator.filter.SplitPackageMerger;
import org.sinytra.connector.locator.filter.SplitPackageMerger.SplitInputPath;
import org.sinytra.connector.transformer.TransformerEnvironment;
import org.sinytra.connector.transformer.jar.FabricModFileMetadata;
import org.sinytra.connector.transformer.jar.JarTransformer;
import org.sinytra.connector.transformer.jar.JarTransformer.TransformableJar;
import org.sinytra.connector.transformer.jar.JarTransformer.TransformedFabricModPath;
import org.sinytra.connector.transformer.jar.MetadataReader;
import org.sinytra.connector.util.ConnectorUtil;
import org.sinytra.launchpad.api.FabricModFactory;

public class ConnectorLocator implements IDependencyLocator {
    private static final Logger LOGGER = LogUtils.getLogger();

    @Override
    public int getPriority() {
        return LOWEST_SYSTEM_PRIORITY;
    }

    @Override
    public void scanMods(List<IModFile> loadedMods, IDiscoveryPipeline pipeline) {
        if (!ConnectorUtil.SHOULD_ENABLE.get()) {
            return;
        }

        try {
            TransformationCacheLock.acquireForLaunch();
            List<IModFile> loadedModsWithDeps = grabLocatedMods(pipeline);
            LocationResult results = locateFabricMods(loadedModsWithDeps, loadedMods);

            results.mods().forEach(pipeline::addModFile);
            ConnectorEarlyLoader.init(results.mods());
            Path generatedAdapterJar = results.generatedJarPath();
            if (Files.isRegularFile(generatedAdapterJar)) {
                pipeline.addPath(generatedAdapterJar, ModFileDiscoveryAttributes.DEFAULT,
                        IncompatibleFileReporting.ERROR);
            }

            loadedModsWithDeps.removeIf(mod -> {
                if (!(mod.getModFileInfo() instanceof StubModFileInfo) && !results.replacedLibraries().contains(mod)) {
                    return false;
                }
                // Other locators still receive FML's original dependency sources, even after removal.
                FMLLoader.getCurrent().addCloseCallback(mod.getContents());
                return true;
            });
        } catch (ModLoadingException e) {
            // Let these pass through
            throw e;
        } catch (Throwable t) {
            // Rethrow other exceptions
            StartupNotificationManager.addModMessage("CONNECTOR LOCATOR ERROR");
            LOGGER.error("Connector locator error", t);
            throw new ModLoadingException(
                    ConnectorEarlyLoader.createGenericLoadingIssue(t, "Fabric mod discovery failed"));
        }
    }

    private LocationResult locateFabricMods(List<IModFile> discoveredMods, List<IModFile> dependencySources)
            throws IOException {
        List<IModFile> discoveredNeoMods = discoveredMods.stream()
                .filter(m -> !(m.getModFileInfo() instanceof StubModFileInfo))
                .toList();

        Collection<String> loadedModIds = discoveredNeoMods.stream()
                .map(IModFile::getModFileInfo)
                .filter(Objects::nonNull)
                .flatMap(info -> info.getMods().stream())
                .map(IModInfo::getModId)
                .collect(Collectors.toUnmodifiableSet());
        List<IModFile> stubs = discoveredMods.stream()
                .filter(m -> m.getModFileInfo() instanceof StubModFileInfo)
                .toList();
        Candidates candidates = selectCandidates(stubs, discoveredNeoMods, dependencySources, loadedModIds,
                FabricLoader.getInstance().getEnvironmentType());

        String mcVersion = determineMcVersion(discoveredNeoMods);
        TransformerEnvironment environment = new ConnectorTransformerEnvironment(mcVersion,
                findCoremodsLibrary(discoveredNeoMods), loadedModIds,
                candidates.selected().stream().map(file -> stub(file).metadata()).toList(), discoveredNeoMods);
        JarTransformer transformer = new JarTransformer(environment);

        List<IModFile> passthroughLibraries = new ArrayList<>();
        List<TransformableJar> uniqueJars = new ArrayList<>();
        for (IModFile candidate : candidates.selected()) {
            if (candidates.pluginLibraries().contains(candidate)) {
                passthroughLibraries.add(createPluginLibrary(JarContents.ofPath(candidate.getFilePath()),
                        candidate.getDiscoveryAttributes()));
            } else {
                uniqueJars.add(buildCandidate(candidate, environment, transformer));
            }
        }

        List<IModFile> survivingMods = new ArrayList<>(discoveredNeoMods.size() + passthroughLibraries.size());
        discoveredNeoMods.stream().filter(mod -> !candidates.replacedLibraries().contains(mod))
                .forEach(survivingMods::add);
        survivingMods.addAll(passthroughLibraries);
        List<Path> renameLibs = survivingMods.stream()
                .map(IModFile::getFilePath)
                .toList();

        List<TransformedFabricModPath> transformed = transformer.transform(uniqueJars, renameLibs);

        List<TransformedFabricModPath> failing = transformed.stream()
                .filter(TransformedFabricModPath::hasFailingMixins)
                .toList();
        MixinTransformSafeguard.prepare(failing);

        // Deal with split packages (thanks modules)
        List<SplitInputPath> splitInput = transformed.stream()
                .map(path -> new SplitInputPath(path.output().path(),
                        path.output().metadata().generated() ? Type.GAMELIBRARY : Type.MOD))
                .toList();
        Path supplement = environment.createCachedJarPath("connector.native.package.supplement");
        var moduleSafeJars = SplitPackageMerger.mergeSplitPackages(splitInput, survivingMods, supplement);

        ModFileDiscoveryAttributes attributes = ModFileDiscoveryAttributes.DEFAULT.withDependencyLocator(this);
        List<IModFile> loadedMods = new ArrayList<>(passthroughLibraries);
        for (var out : moduleSafeJars.jars()) {
            JarContents contents = JarContents.ofFilteredPaths(out.paths());
            DataResult<IModFile> result = FabricModFactory.createModFile(contents, attributes, out.type());
            loadedMods.add(result.getOrThrow(msg -> new RuntimeException(
                    "Invalid mod file %s: %s".formatted(contents.getPrimaryPath(), msg))));
        }
        if (moduleSafeJars.hasPluginSupplement()) {
            loadedMods.add(createPluginLibrary(JarContents.ofPath(supplement), attributes));
        }

        return new LocationResult(loadedMods, environment.getGeneratedJarPath(), candidates.replacedLibraries());
    }

    static Candidates selectCandidates(List<IModFile> stubs, List<IModFile> nativeFiles,
            List<IModFile> dependencySources, Collection<String> nativeIds, EnvType side) throws IOException {
        return NativeLibrarySelection.select(stubs, nativeFiles, dependencySources, nativeIds, side);
    }

    static StubModFileInfo stub(IModFile file) {
        return (StubModFileInfo) file.getModFileInfo();
    }

    private static IModFile createPluginLibrary(JarContents contents, ModFileDiscoveryAttributes attributes) {
        return IModFile.create(contents, JarModsDotTomlModFileReader::manifestParser, Type.LIBRARY, attributes);
    }

    private static TransformableJar buildCandidate(IModFile file, TransformerEnvironment environment,
            JarTransformer transformer) throws IOException {
        LoaderModMetadata loaderModMetadata = stub(file).metadata();
        FabricModFileMetadata metadata = MetadataReader.readJarMetadata(file.getContents(), loaderModMetadata,
                environment);
        // FML collapses punctuation in automatic module names. Keep generated library IDs distinct.
        String id = loaderModMetadata.getId();
        String name = metadata.generated()
                ? "lib" + HexFormat.of().formatHex(id.getBytes(StandardCharsets.UTF_8))
                : id + "$fabric";
        File input = file.getFilePath().toFile();
        return transformer.cacheTransformableJar(input, metadata, name);
    }

    @Nullable
    private static IModFile findCoremodsLibrary(List<IModFile> mods) {
        return mods.stream()
                .filter(m -> m.getId().equals("neoforge.coremods"))
                .findAny()
                .orElse(null);
    }

    static int getNestingLevel(IModFile file) {
        int level = 0;
        for (IModFile f = file.getDiscoveryAttributes().parent(); f != null; f = f.getDiscoveryAttributes().parent()) {
            level++;
        }
        return level;
    }

    @SuppressWarnings("unchecked")
    private static List<IModFile> grabLocatedMods(IDiscoveryPipeline pipeline) throws Exception {
        Field field = pipeline.getClass().getDeclaredField("loadedFiles");
        field.setAccessible(true);
        return (List<IModFile>) field.get(pipeline);
    }

    private static String determineMcVersion(Collection<IModFile> loadedMods) {
        String known = FMLLoader.getCurrent().getVersionInfo().mcVersion();
        if (known != null) {
            return known;
        }

        for (var modFile : loadedMods) {
            var mods = modFile.getModFileInfo().getMods();
            if (mods.isEmpty()) {
                continue;
            }
            var mainMod = mods.getFirst();
            if (modFile.getId().equals("minecraft")) {
                return mainMod.getVersion().toString();
            }
        }

        throw new RuntimeException("Unable to determine minecraft version");
    }

    record Candidates(List<IModFile> selected, Set<IModFile> pluginLibraries, Set<IModFile> replacedLibraries) {
    }

    private record LocationResult(List<IModFile> mods, Path generatedJarPath, Set<IModFile> replacedLibraries) {
    }
}
