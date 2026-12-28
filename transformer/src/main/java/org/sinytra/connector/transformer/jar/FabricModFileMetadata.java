package org.sinytra.connector.transformer.jar;

import java.util.Collection;
import java.util.Set;
import java.util.jar.Attributes;

import net.fabricmc.loader.impl.metadata.LoaderModMetadata;
import org.jetbrains.annotations.Nullable;

import org.sinytra.connector.transformer.api.CandidateJarMetadata;

public record FabricModFileMetadata(
        LoaderModMetadata modMetadata,
        Collection<String> visibleMixinConfigs,
        Collection<String> mixinConfigs,
        Set<String> refmaps,
        Set<String> externalRefmaps,
        Set<String> mixinPackages,
        Set<String> mixinClasses,
        @Nullable Set<String> transformMixinClasses,
        Attributes manifestAttributes,
        boolean containsAT,
        boolean generated) implements CandidateJarMetadata {
}
