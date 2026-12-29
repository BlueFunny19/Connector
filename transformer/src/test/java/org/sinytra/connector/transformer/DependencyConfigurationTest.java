package org.sinytra.connector.transformer;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.fabricmc.loader.impl.metadata.DependencyOverrides;
import net.fabricmc.loader.impl.metadata.LoaderModMetadata;
import net.fabricmc.loader.impl.metadata.ModMetadataParser;
import net.fabricmc.loader.impl.metadata.ParseMetadataException;
import net.fabricmc.loader.impl.metadata.VersionOverrides;
import org.junit.jupiter.api.Test;

class DependencyConfigurationTest {
    @Test
    void prefersInstalledPrimaryIdsAndUsesOnlySelectedProviders() throws IOException, ParseMetadataException {
        var first = metadata("alpha", "[\"class\",\"shared\",\"installed\"]");
        var second = metadata("class", "[\"alpha\",\"shared\"]");
        var installed = Set.of("installed", "native");
        var configured = Map.of("class", List.of("stand_in"), "native", List.of("shared"),
                "missing", List.of("unknown"));

        var dependencies = DependencyConfiguration.withProviders(installed, configured, List.of(second, first));
        assertEquals(Map.of("class", "class_nojpms", "shared", "alpha", "stand_in", "class_nojpms"),
                dependencies.activeAliases());
        assertNull(dependencies.findAlternative("alpha"));
        assertNull(dependencies.findAlternative("installed"));
        assertNull(dependencies.findAlternative("unknown"));
        assertEquals(dependencies.cacheKey(),
                DependencyConfiguration.withProviders(installed, configured, List.of(first, second)).cacheKey());
    }

    @Test
    void distinguishesGenuineProvidersFromConfiguredStandInsInTheCache() throws IOException, ParseMetadataException {
        var provider = metadata("canonical", "[\"alias\"]");
        var configured = new DependencyConfiguration(Set.of("canonical"), Map.of("canonical", List.of("alias")));
        var genuine = DependencyConfiguration.withProviders(Set.of(), Map.of(), List.of(provider));
        var shadowed = DependencyConfiguration.withProviders(Set.of("alias"), Map.of(), List.of(provider));

        assertEquals(configured.activeAliases(), genuine.activeAliases());
        assertNotEquals(configured.cacheKey(), genuine.cacheKey());
        assertNotEquals(genuine.cacheKey(), shadowed.cacheKey());
        assertEquals("", shadowed.cacheKey());
    }

    @Test
    void combinesAdmittedAndSelectedProvidersWithoutChangingPrimaryIdPrecedence()
            throws IOException, ParseMetadataException {
        var selected = metadata("class", "[\"shared\"]");
        var installed = Set.of("installed", "zz_provider");
        var configured = Map.of("zz_provider", List.of("admitted_alias", "configured_only"));
        var admitted = Map.of("zz_provider", List.of("shared", "class", "installed", "admitted_alias"));

        var combined = DependencyConfiguration.withProviders(installed, configured, List.of(selected), admitted);
        var withoutAdmitted = DependencyConfiguration.withProviders(installed, configured, List.of(selected));

        assertEquals(Map.of("class", "class_nojpms", "shared", "class_nojpms", "admitted_alias", "zz_provider",
                "configured_only", "zz_provider"), combined.activeAliases());
        assertEquals(withoutAdmitted.activeAliases(), combined.activeAliases());
        assertNotEquals(withoutAdmitted.cacheKey(), combined.cacheKey());
    }

    private static LoaderModMetadata metadata(String id, String provides) throws IOException, ParseMetadataException {
        var json = """
                {"schemaVersion":1,"id":"%s","version":"1.0.0","provides":%s}
                """.formatted(id, provides);
        return ModMetadataParser.parseMetadata(new ByteArrayInputStream(json.getBytes(UTF_8)), id + ".jar",
                List.of(), new VersionOverrides(), new DependencyOverrides(Path.of("nonexistent")), false);
    }
}
