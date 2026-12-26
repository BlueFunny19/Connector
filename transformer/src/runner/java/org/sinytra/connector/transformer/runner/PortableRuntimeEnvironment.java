package org.sinytra.connector.transformer.runner;

import static cpw.mods.modlauncher.api.LambdaExceptionUtils.uncheck;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import net.fabricmc.api.EnvType;
import net.fabricmc.loader.impl.launch.FabricMixinBootstrap;
import net.fabricmc.loader.impl.metadata.DependencyOverrides;
import net.fabricmc.loader.impl.metadata.LoaderModMetadata;
import net.fabricmc.loader.impl.metadata.VersionOverrides;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.service.MixinService;

import net.neoforged.art.api.ClassProvider;

import org.sinytra.adapter.api.ClassLookup;
import org.sinytra.connector.transformer.TransformerBytecodeProvider;
import org.sinytra.connector.transformer.TransformerEnvironment;
import org.sinytra.connector.transformer.jar.SimpleClassLookup;
import org.sinytra.connector.transformer.runner.runtime.MixinServiceProbe;
import org.sinytra.connector.transformer.transform.TransformProgressMeter;

public class PortableRuntimeEnvironment implements TransformerEnvironment {
    private static final VersionOverrides VERSION_OVERRIDES = new VersionOverrides();
    private static final DependencyOverrides DEPENDENCY_OVERRIDES = new DependencyOverrides(Path.of("nonexistent"));

    private final ProbeWorkspace workspace;
    private final Path auditLogPath;
    private final Path cleanPath;
    private final Path generatedJarPath;
    private final String mappedSuffix;

    public PortableRuntimeEnvironment(ProbeWorkspace workspace, Path cleanPath, String gameVersion) throws IOException {
        this.workspace = workspace;
        this.auditLogPath = workspace.output("audit_log.txt");
        this.cleanPath = cleanPath;
        this.generatedJarPath = workspace.jar("generated.jar");
        this.mappedSuffix = "_mapped_moj_" + gameVersion;
    }

    @Override
    public EnvType getEnvType() {
        return EnvType.CLIENT;
    }

    @Override
    public Path getGeneratedJarPath() {
        return this.generatedJarPath;
    }

    @Override
    public ClassLookup getCleanClassLookup() {
        return uncheck(() -> SimpleClassLookup.open(this.cleanPath));
    }

    @Override
    public ClassProvider getRuntimeClassProvider(List<Path> libraries) {
        return ClassProvider.fromPaths(libraries.toArray(Path[]::new));
    }

    @Override
    public LoaderModMetadata wrapModMetadata(LoaderModMetadata metadata) {
        return metadata;
    }

    @Override
    public TransformProgressMeter createProgressMeter(String msg, int steps) {
        return new DummyProgressMeter();
    }

    @Override
    public Path createCachedJarPath(String name) throws IOException {
        return this.workspace.jar(name + this.mappedSuffix + ".jar");
    }

    @Override
    public Path getAuditReportPath() {
        return this.auditLogPath;
    }

    @Override
    public VersionOverrides getVersionOverrides() {
        return VERSION_OVERRIDES;
    }

    @Override
    public Supplier<DependencyOverrides> getDependencyOverrides() {
        return () -> DEPENDENCY_OVERRIDES;
    }

    @Override
    public void setGlobalBytecodeLoader(@Nullable TransformerBytecodeProvider loader) {
        MixinServiceProbe service = (MixinServiceProbe) MixinService.getService();
        service.setLoader(loader == null ? null : loader::getByteCode);
    }

    @Override
    public RuntimeException onTransformationError(String msg, Throwable throwable) {
        return new RuntimeException(msg, throwable);
    }

    @Override
    public int getFabricMixinCompatibility(LoaderModMetadata metadata) {
        return FabricMixinBootstrap.getMixinCompat(metadata);
    }

    @Override
    public String getJarCacheVersion() {
        // Probe evaluates a fresh input set on each run, including an arbitrary classpath and clean jar.
        return UUID.randomUUID().toString();
    }

    private static class DummyProgressMeter implements TransformProgressMeter {
        @Override
        public void increment() {
        }

        @Override
        public void complete() {
        }
    }
}
