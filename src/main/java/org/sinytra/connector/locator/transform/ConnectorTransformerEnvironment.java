package org.sinytra.connector.locator.transform;

import static cpw.mods.modlauncher.api.LambdaExceptionUtils.uncheck;

import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import cpw.mods.modlauncher.serviceapi.ILaunchPluginService;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.impl.launch.FabricMixinBootstrap;
import net.fabricmc.loader.impl.metadata.DependencyOverrides;
import net.fabricmc.loader.impl.metadata.LoaderModMetadata;
import net.fabricmc.loader.impl.metadata.VersionOverrides;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.launch.MixinLaunchPluginLegacy;
import org.spongepowered.asm.service.MixinService;

import net.neoforged.art.api.ClassProvider;
import net.neoforged.fml.ModLoadingException;
import net.neoforged.fml.ModLoadingIssue;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.fml.loading.LibraryFinder;
import net.neoforged.fml.loading.MavenCoordinate;
import net.neoforged.fml.loading.progress.ProgressMeter;
import net.neoforged.fml.loading.progress.StartupNotificationManager;
import net.neoforged.neoforgespi.locating.IModFile;

import org.sinytra.adapter.api.ClassLookup;
import org.sinytra.connector.ConnectorEarlyLoader;
import org.sinytra.connector.locator.ConnectorFabricModMetadata;
import org.sinytra.connector.locator.DependencyResolver;
import org.sinytra.connector.locator.EmbeddedDependencies;
import org.sinytra.connector.transformer.DependencyConfiguration;
import org.sinytra.connector.transformer.TransformerBytecodeProvider;
import org.sinytra.connector.transformer.TransformerEnvironment;
import org.sinytra.connector.transformer.jar.SimpleClassLookup;
import org.sinytra.connector.transformer.transform.TransformProgressMeter;
import org.sinytra.connector.util.ConnectorConfig;
import org.sinytra.connector.util.ConnectorUtil;

public class ConnectorTransformerEnvironment implements TransformerEnvironment {
    // Keep this outside of BytecodeFixerUpperFrontend to prevent unnecessary static init of patches when we only need
    // the jar path
    private static final Path GENERATED_JAR_PATH = ConnectorUtil.CONNECTOR_FOLDER
            .resolve("adapter/adapter_generated_mixins.jar");
    private static final Path AUDIT_REPORT_PATH = ConnectorUtil.CONNECTOR_FOLDER.resolve("patch_audit.txt");
    private static final String MAPPED_SUFFIX = "_mapped_moj_" + FMLLoader.versionInfo().mcVersion();
    private static final VarHandle TRANSFORMER_LOADER_FIELD = uncheck(
            () -> MethodHandles.privateLookupIn(MixinLaunchPluginLegacy.class, MethodHandles.lookup()).findVarHandle(
                    MixinLaunchPluginLegacy.class, "transformerLoader", ILaunchPluginService.ITransformerLoader.class));

    private final Collection<IModFile> loadedModFiles;
    private final Map<String, String> providers;
    private final DependencyConfiguration dependencies;
    private final Set<Path> outputs = new HashSet<>();

    public ConnectorTransformerEnvironment(Collection<IModFile> loadedModFiles, Map<String, String> providers) {
        this.loadedModFiles = loadedModFiles;
        this.providers = providers;
        this.dependencies = new DependencyConfiguration(providers.keySet(),
                ConnectorConfig.INSTANCE.get().globalModAliases().asMap());
    }

    @Override
    public DependencyConfiguration getDependencyConfiguration() {
        return this.dependencies;
    }

    @Override
    public Path getAuditReportPath() {
        return AUDIT_REPORT_PATH;
    }

    @Override
    public Path getGeneratedJarPath() {
        return GENERATED_JAR_PATH;
    }

    @Override
    public ClassLookup getCleanClassLookup() {
        String mcAndNeoFormVersion = FMLLoader.versionInfo().mcAndNeoFormVersion();
        if (FMLEnvironment.production) {
            MavenCoordinate coords = new MavenCoordinate("net.minecraft",
                    FMLEnvironment.dist.isClient() ? "client" : "server", "", "srg", mcAndNeoFormVersion);
            Path path = LibraryFinder.findPathForMaven(coords);
            if (!Files.exists(path)) {
                throw new ModLoadingException(
                        ModLoadingIssue.error("fml.modloadingissue.corrupted_installation").withAffectedPath(path));
            }
            return uncheck(() -> SimpleClassLookup.open(path));
        } else {
            // Search for system property
            Path cleanPath = Optional.ofNullable(System.getProperty("connector.clean.path"))
                    .map(Path::of)
                    .filter(Files::exists)
                    .orElseThrow(() -> new RuntimeException("Could not determine clean minecraft artifact path"));
            return uncheck(() -> SimpleClassLookup.open(cleanPath));
        }
    }

    @Override
    public ClassProvider getRuntimeClassProvider(List<Path> libraries) {
        ClassProvider classProvider = ClassProvider.fromPaths(libraries.toArray(Path[]::new));
        return EarlyJSCoremodTransformer.create(classProvider, this.loadedModFiles);
    }

    @Override
    public LoaderModMetadata wrapModMetadata(LoaderModMetadata metadata) {
        return new ConnectorFabricModMetadata(metadata, this.dependencies, this.providers);
    }

    @Override
    public TransformProgressMeter createProgressMeter(String msg, int steps) {
        return new FMLProgressMeter(StartupNotificationManager.prependProgressBar(msg, steps));
    }

    @Override
    public Path createCachedJarPath(String name) throws IOException {
        // Additional mod directories can contain different jars with the same filename.
        // Reserve destinations during discovery, before the worker threads start writing.
        Path output = ConnectorUtil.CONNECTOR_FOLDER.resolve(name + MAPPED_SUFFIX + ".jar");
        int index = 1;
        while (!outputs.add(output)) {
            index++;
            output = ConnectorUtil.CONNECTOR_FOLDER.resolve(name + "-" + index + MAPPED_SUFFIX + ".jar");
        }
        return output;
    }

    @Override
    public EnvType getEnvType() {
        return FabricLoader.getInstance().getEnvironmentType();
    }

    @Override
    public VersionOverrides getVersionOverrides() {
        return DependencyResolver.VERSION_OVERRIDES;
    }

    @Override
    public Supplier<DependencyOverrides> getDependencyOverrides() {
        return DependencyResolver.DEPENDENCY_OVERRIDES;
    }

    @Override
    public void setGlobalBytecodeLoader(@Nullable TransformerBytecodeProvider loader) {
        try {
            MixinLaunchPluginLegacy plugin = (MixinLaunchPluginLegacy) MixinService.getService().getBytecodeProvider();
            ILaunchPluginService.ITransformerLoader bridge = loader == null ? null : loader::getByteCode;
            TRANSFORMER_LOADER_FIELD.set(plugin, bridge);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    @Override
    public RuntimeException onTransformationError(String message, Throwable cause) {
        return new ModLoadingException(ConnectorEarlyLoader.createGenericLoadingIssue(cause, message));
    }

    @Override
    public int getFabricMixinCompatibility(LoaderModMetadata metadata) {
        return FabricMixinBootstrap.getMixinCompat(metadata);
    }

    @Override
    public String getJarCacheVersion() {
        return EmbeddedDependencies.getJarCacheVersion() + this.dependencies.cacheKey();
    }

    private record FMLProgressMeter(ProgressMeter handle) implements TransformProgressMeter {
        @Override
        public void increment() {
            this.handle.increment();
        }

        @Override
        public void complete() {
            this.handle.complete();
        }
    }
}
