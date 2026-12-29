package org.sinytra.connector.transformer;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import net.fabricmc.api.EnvType;
import net.fabricmc.loader.impl.metadata.LoaderModMetadata;
import org.jetbrains.annotations.Nullable;

import net.neoforged.art.api.ClassProvider;

import org.sinytra.adapter.api.ClassLookup;
import org.sinytra.connector.transformer.transform.TransformProgressMeter;

public interface TransformerEnvironment {
    Path getAuditReportPath();

    Path getGeneratedJarPath();

    ClassLookup getCleanClassLookup();

    ClassProvider getRuntimeClassProvider(List<Path> libraries);

    TransformProgressMeter createProgressMeter(String msg, int steps);

    Path createCachedJarPath(String name) throws IOException;

    EnvType getEnvType();

    void setGlobalBytecodeLoader(@Nullable TransformerBytecodeProvider loader);

    RuntimeException onTransformationError(String msg, Throwable throwable);

    int getFabricMixinCompatibility(LoaderModMetadata metadata);

    /** Return null to reanalyze the inputs without reading or publishing a cache entry. */
    @Nullable
    String getJarCacheVersion();

    @Nullable
    default DependencyConfiguration getDependencyConfiguration() {
        return null;
    }
}
