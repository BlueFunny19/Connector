package org.sinytra.connector.locator;

import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import com.google.common.base.Suppliers;
import com.google.common.collect.HashMultimap;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.impl.launch.FabricMixinBootstrap;
import net.fabricmc.loader.impl.metadata.LoaderModMetadata;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.service.IClassBytecodeProvider;
import org.spongepowered.asm.service.MixinService;

import net.neoforged.art.api.ClassProvider;
import net.neoforged.fml.ModLoadingException;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.fml.loading.mixin.FMLMixinService;
import net.neoforged.fml.loading.mixin.MixinFacade;
import net.neoforged.fml.loading.progress.ProgressMeter;
import net.neoforged.fml.loading.progress.StartupNotificationManager;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.transformation.BytecodeProvider;

import org.sinytra.adapter.api.ClassLookup;
import org.sinytra.connector.ConnectorEarlyLoader;
import org.sinytra.connector.transformer.DependencyConfiguration;
import org.sinytra.connector.transformer.TransformerBytecodeProvider;
import org.sinytra.connector.transformer.TransformerEnvironment;
import org.sinytra.connector.transformer.jar.EarlyCoremodTransformer;
import org.sinytra.connector.transformer.jar.SimpleClassLookup;
import org.sinytra.connector.transformer.transform.TransformProgressMeter;
import org.sinytra.connector.util.ConnectorConfig;
import org.sinytra.connector.util.ConnectorUtil;
import org.sinytra.connector.util.GameCodeRetriever;
import org.sinytra.launchpad.impl.LaunchpadImpl;

@SuppressWarnings("UnstableApiUsage")
public class ConnectorTransformerEnvironment implements TransformerEnvironment {
    // Keep this outside of BytecodeFixerUpperFrontend to prevent unnecessary static init of patches when we only need
    // the jar path
    private static final String GENERATED_JAR_PATH = "adapter/adapter_generated_mixins.jar";
    private static final String AUDIT_REPORT_PATH = "patch_audit.txt";

    private final String mcVersion;
    @Nullable
    private final IModFile coremodsFile;
    private final Supplier<DependencyConfiguration> dependencies;
    @Nullable
    private EarlyMixin earlyMixin;

    public ConnectorTransformerEnvironment(String mcVersion, @Nullable IModFile coremodsFile,
            Collection<String> knownMods, Collection<? extends LoaderModMetadata> selected) {
        this(mcVersion, coremodsFile, knownMods, selected, List.of());
    }

    ConnectorTransformerEnvironment(String mcVersion, @Nullable IModFile coremodsFile,
            Collection<String> knownMods, Collection<? extends LoaderModMetadata> selected, List<IModFile> admitted) {
        this.mcVersion = mcVersion;
        this.coremodsFile = coremodsFile;
        this.dependencies = Suppliers.memoize(() -> createDependencyConfiguration(
                knownMods, ConnectorConfig.INSTANCE.get().globalModAliases().asMap(), selected, admitted));
    }

    static DependencyConfiguration createDependencyConfiguration(Collection<String> knownMods,
            Map<String, ? extends Collection<String>> aliases, Collection<? extends LoaderModMetadata> selected,
            List<IModFile> admitted) {
        HashMultimap<String, String> admittedProvides = null;
        for (IModFile file : admitted) {
            var info = file.getModFileInfo();
            if (info == null || info.getMods().isEmpty()
                    || !(info.getFileProperties()
                            .get(LaunchpadImpl.FABRIC_METADATA) instanceof LoaderModMetadata metadata)) {
                continue;
            }

            var provided = metadata.getProvides();
            if (provided.isEmpty()) {
                continue;
            }
            if (admittedProvides == null) {
                admittedProvides = HashMultimap.create();
            }
            // The provider has already been admitted by FML, so use its registered ID as-is.
            admittedProvides.putAll(info.getMods().getFirst().getModId(), provided);
        }
        return DependencyConfiguration.withProviders(knownMods, aliases, selected,
                admittedProvides == null ? Map.of() : admittedProvides.asMap());
    }

    @Override
    public Path getAuditReportPath() {
        return getCacheDir().resolve(AUDIT_REPORT_PATH);
    }

    @Override
    public Path getGeneratedJarPath() {
        return getCacheDir().resolve(GENERATED_JAR_PATH);
    }

    @Override
    public ClassLookup getCleanClassLookup() {
        try {
            Path cleanJarPath = GameCodeRetriever.getCleanMinecraftJar(this.mcVersion, this);
            return new SimpleClassLookup(ClassProvider.fromPaths(cleanJarPath));
        } catch (Exception e) {
            throw new ModLoadingException(
                    ConnectorEarlyLoader.createGenericLoadingIssue(e, "Failed to retrieve clean game code"));
        }
    }

    @Override
    public ClassProvider getRuntimeClassProvider(List<Path> libraries) {
        ClassProvider classProvider = ClassProvider.fromPaths(libraries.toArray(Path[]::new));
        if (this.coremodsFile == null) {
            return classProvider;
        }
        return EarlyCoremodTransformer.create(classProvider, this.coremodsFile);
    }

    @Override
    public TransformProgressMeter createProgressMeter(String msg, int steps) {
        return new FMLProgressMeter(StartupNotificationManager.prependProgressBar(msg, steps));
    }

    @Override
    public Path createCachedJarPath(String name) throws IOException {
        Path dir = getCacheDir();
        Files.createDirectories(dir);
        return dir.resolve(name + ".jar");
    }

    @Override
    public EnvType getEnvType() {
        return FabricLoader.getInstance().getEnvironmentType();
    }

    @Override
    public void setGlobalBytecodeLoader(@Nullable TransformerBytecodeProvider loader) {
        if (loader == null) {
            if (this.earlyMixin != null) {
                var scope = this.earlyMixin;
                this.earlyMixin = null;
                scope.close();
            }
            return;
        }

        if (this.earlyMixin == null) {
            this.earlyMixin = EarlyMixin.open();
        }
        var service = this.earlyMixin.service();
        service.setBytecodeProvider(BytecodeProviderBridge.create(loader, service));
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
    @Nullable
    public String getJarCacheVersion() {
        return ConnectorUtil.getJarCacheVersion();
    }

    @Override
    public DependencyConfiguration getDependencyConfiguration() {
        return this.dependencies.get();
    }

    static Path getCacheDir() {
        return FMLPaths.GAMEDIR.get().resolve(".cache/connector");
    }

    private record EarlyMixin(MixinFacade facade, FMLMixinService service,
            @Nullable IClassBytecodeProvider previousProvider) implements AutoCloseable {
        private static EarlyMixin open() {
            // FML initializes its own facade only after discovery. Its constructor leaves the provider in place.
            var facade = new MixinFacade();
            var service = (FMLMixinService) MixinService.getService();
            IClassBytecodeProvider previous;
            try {
                previous = service.getBytecodeProvider();
            } catch (IllegalStateException ignored) {
                // FML throws when no provider has been installed yet.
                previous = null;
            }
            return new EarlyMixin(facade, service, previous);
        }

        @Override
        public void close() {
            try {
                this.facade.close();
            } finally {
                // FML clears the shared service's provider on close.
                this.service.setBytecodeProvider(this.previousProvider);
            }
        }
    }

    private static final class BytecodeProviderBridge {
        private static final MethodHandle CONSTRUCTOR = findConstructor();

        private static MethodHandle findConstructor() {
            try {
                Class<?> providerType = Class.forName("net.neoforged.fml.loading.mixin.FMLClassBytecodeProvider");
                MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(providerType, MethodHandles.lookup());
                return lookup.findConstructor(providerType,
                        MethodType.methodType(void.class, BytecodeProvider.class, FMLMixinService.class));
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Cannot access the FML 12 Mixin bytecode provider", e);
            }
        }

        private static IClassBytecodeProvider create(TransformerBytecodeProvider loader, FMLMixinService service) {
            try {
                BytecodeProvider provider = loader::getByteCode;
                return (IClassBytecodeProvider) CONSTRUCTOR.invoke(provider, service);
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable e) {
                throw new IllegalStateException("Cannot install the Connector Mixin bytecode provider", e);
            }
        }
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
