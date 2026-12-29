package org.sinytra.connector.transformer.runner;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Supplier;

import net.fabricmc.api.EnvType;
import net.fabricmc.loader.impl.metadata.LoaderModMetadata;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.FabricUtil;
import org.spongepowered.asm.service.MixinService;

import net.neoforged.art.api.ClassProvider;
import net.neoforged.neoforgespi.locating.IModFile;

import org.sinytra.adapter.api.ClassLookup;
import org.sinytra.connector.transformer.TransformerBytecodeProvider;
import org.sinytra.connector.transformer.TransformerEnvironment;
import org.sinytra.connector.transformer.jar.EarlyCoremodTransformer;
import org.sinytra.connector.transformer.jar.SimpleClassLookup;
import org.sinytra.connector.transformer.runner.runtime.MixinServiceProbe;
import org.sinytra.connector.transformer.transform.TransformProgressMeter;

public class PortableRuntimeEnvironment implements TransformerEnvironment {
    private final Path outputDir;
    private final Path auditLogPath;
    private final Supplier<ClassLookup> cleanLookup;
    private final Path generatedJarPath;
    private final String mappedSuffix;

    @Nullable
    private IModFile coremodsFile;

    public PortableRuntimeEnvironment(Path outputDir, Path auditLogPath, Path cleanPath, Path generatedJarPath,
            String gameVersion) {
        this(outputDir, auditLogPath, () -> new SimpleClassLookup(ClassProvider.fromPaths(cleanPath)), generatedJarPath,
                gameVersion);
    }

    PortableRuntimeEnvironment(Path outputDir, Path auditLogPath, Supplier<ClassLookup> cleanLookup,
            Path generatedJarPath, String gameVersion) {
        this.outputDir = outputDir;
        this.auditLogPath = auditLogPath;
        this.cleanLookup = cleanLookup;
        this.generatedJarPath = generatedJarPath;
        this.mappedSuffix = "_tx_" + gameVersion;
    }

    public void setCoremodsFile(@Nullable IModFile coremodsFile) {
        this.coremodsFile = coremodsFile;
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
        return this.cleanLookup.get();
    }

    @Override
    public ClassProvider getRuntimeClassProvider(List<Path> libraries) {
        ClassProvider classProvider = ClassProvider.fromPaths(libraries.toArray(Path[]::new));
        if (this.coremodsFile != null) {
            return EarlyCoremodTransformer.create(classProvider, this.coremodsFile);
        }
        return classProvider;
    }

    @Override
    public TransformProgressMeter createProgressMeter(String msg, int steps) {
        return new DummyProgressMeter();
    }

    @Override
    public Path createCachedJarPath(String name) {
        return this.outputDir.resolve(name + this.mappedSuffix + ".jar");
    }

    @Override
    public Path getAuditReportPath() {
        return this.auditLogPath;
    }

    @Override
    public void setGlobalBytecodeLoader(@Nullable TransformerBytecodeProvider loader) {
        MixinServiceProbe service = (MixinServiceProbe) MixinService.getService();
        service.setLoader(loader);
    }

    @Override
    public RuntimeException onTransformationError(String msg, Throwable throwable) {
        return new RuntimeException(msg, throwable);
    }

    @Override
    public int getFabricMixinCompatibility(LoaderModMetadata metadata) {
        return FabricUtil.COMPATIBILITY_0_10_0;
    }

    @Override
    @Nullable
    public String getJarCacheVersion() {
        return null;
    }

    //@formatter:off
    private static class DummyProgressMeter implements TransformProgressMeter {
        @Override public void increment() {}
        @Override public void complete() {}
    }
    //@formatter:on
}
