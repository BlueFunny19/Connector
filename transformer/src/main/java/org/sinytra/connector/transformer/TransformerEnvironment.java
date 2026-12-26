package org.sinytra.connector.transformer;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Supplier;

import net.fabricmc.api.EnvType;
import net.fabricmc.loader.impl.metadata.DependencyOverrides;
import net.fabricmc.loader.impl.metadata.LoaderModMetadata;
import net.fabricmc.loader.impl.metadata.VersionOverrides;
import org.jetbrains.annotations.Nullable;

import net.neoforged.art.api.ClassProvider;

import org.sinytra.adapter.api.ClassLookup;
import org.sinytra.connector.transformer.transform.TransformProgressMeter;

public interface TransformerEnvironment {
    Path getAuditReportPath();

    Path getGeneratedJarPath();

    ClassLookup getCleanClassLookup();

    ClassProvider getRuntimeClassProvider(List<Path> libraries);

    LoaderModMetadata wrapModMetadata(LoaderModMetadata metadata);

    TransformProgressMeter createProgressMeter(String msg, int steps);

    Path createCachedJarPath(String name) throws IOException;

    EnvType getEnvType();

    VersionOverrides getVersionOverrides();

    Supplier<DependencyOverrides> getDependencyOverrides();

    void setGlobalBytecodeLoader(@Nullable TransformerBytecodeProvider loader);

    RuntimeException onTransformationError(String msg, Throwable throwable);

    int getFabricMixinCompatibility(LoaderModMetadata metadata);

    String getJarCacheVersion();

    @Nullable
    default DependencyConfiguration getDependencyConfiguration() {
        return null;
    }
}
