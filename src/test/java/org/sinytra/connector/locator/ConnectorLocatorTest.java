package org.sinytra.connector.locator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import com.electronwill.nightconfig.core.Config;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.metadata.version.VersionPredicate;
import org.apache.maven.artifact.versioning.DefaultArtifactVersion;
import org.apache.maven.artifact.versioning.VersionRange;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.neoforged.art.api.Transformer.ResourceEntry;
import net.neoforged.fml.jarcontents.JarContents;
import net.neoforged.fml.loading.UniqueModListBuilder;
import net.neoforged.fml.loading.moddiscovery.ModFile;
import net.neoforged.fml.loading.moddiscovery.ModFileInfo;
import net.neoforged.fml.loading.moddiscovery.NightConfigWrapper;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.locating.ModFileDiscoveryAttributes;

import org.sinytra.connector.transformer.jar.MetadataReader;
import org.sinytra.connector.transformer.transform.FabricMetadataTransformer;
import org.sinytra.launchpad.impl.LaunchpadImpl;
import org.sinytra.launchpad.impl.VersionConverter;

class ConnectorLocatorTest {
    @Test
    void letsDistinctRootModsWithTheSameFilenameReachDependencyDiscovery(@TempDir Path root) throws IOException {
        try (var first = rootJar(root.resolve("first/identical.jar"), "actual_first", null);
                var second = rootJar(root.resolve("second/identical.jar"), "actual_second", null);
                var duplicate = rootJar(root.resolve("duplicate/identical.jar"), "actual_first", null)) {
            var roots = new UniqueModListBuilder(List.of(read(first), read(second), read(duplicate))).buildUniqueList();
            var ids = roots.modFiles().stream().map(file -> ConnectorLocator.stub(file).metadata().getId()).toList();
            assertEquals(2, ids.size());
            assertEquals(Set.of("actual_first", "actual_second"), Set.copyOf(ids));
            assertEquals(List.of(duplicate.getPrimaryPath()), roots.discardedFiles().stream()
                    .map(ModFile::getFilePath).toList());
        }
    }

    @Test
    void leavesExplicitModuleIdentityToFml(@TempDir Path root) throws IOException {
        try (var first = rootJar(root.resolve("first.jar"), "actual_first", "shared.explicit.module");
                var second = rootJar(root.resolve("second.jar"), "actual_second", "shared.explicit.module")) {
            var roots = new UniqueModListBuilder(List.of(read(first), read(second))).buildUniqueList();
            assertEquals(List.of(first.getPrimaryPath()), roots.modFiles().stream().map(ModFile::getFilePath).toList());
        }
    }

    @Test
    void rewritesAdmittedFabricAliasesToFmlPrimaryIdsWithoutRelaxingTheVersion(@TempDir Path root) throws Exception {
        try (var providerJar = fabricJar(root.resolve("provider.jar"), """
                {"schemaVersion":1,"id":"fabric_api_source","version":"1.6.0",
                 "provides":["discovery_api_alias","native_api"]}
                """, null);
                var nativeJar = fabricJar(root.resolve("ordinary.jar"), """
                        {"schemaVersion":1,"id":"native_api","version":"1.6.0","provides":["ignored_alias"]}
                        """, null)) {
            var provider = admittedMod(providerJar, "admitted_api", MetadataReader.readModMetadata(providerJar));
            var nativeMod = admittedMod(nativeJar, "native_api", true);
            var dependencies = ConnectorTransformerEnvironment.createDependencyConfiguration(
                    Set.of("admitted_api", "native_api"), Map.of("native_api", List.of("discovery_api_alias")),
                    List.of(), List.of(provider, nativeMod));

            String consumer = """
                    {"schemaVersion":1,"id":"consumer","version":"1.0.0","depends":{
                      "discovery_api_alias":">=1.5.0 <2.0.0","native_api":"=1.6.0","ignored_alias":"~3"
                    }}
                    """;
            var transformed = new FabricMetadataTransformer(dependencies).process(ResourceEntry.create(
                    "fabric.mod.json", 0, consumer.getBytes(StandardCharsets.UTF_8)));
            var depends = JsonParser.parseString(new String(transformed.getData(), StandardCharsets.UTF_8))
                    .getAsJsonObject().getAsJsonObject("depends");
            assertEquals(JsonParser.parseString("""
                    {"admitted_api":">=1.5.0 <2.0.0","native_api":"=1.6.0","ignored_alias":"~3"}
                    """), depends);

            var predicate = VersionPredicate.parse(depends.get("admitted_api").getAsString());
            var fmlRange = VersionRange.createFromVersionSpec(VersionConverter.convert(List.of(predicate)));
            assertTrue(fmlRange.containsVersion(provider.getModFileInfo().getMods().getFirst().getVersion()));
            assertFalse(fmlRange.containsVersion(new DefaultArtifactVersion("1.4.99")));
            assertFalse(fmlRange.containsVersion(new DefaultArtifactVersion("2.0.0")));
        }
    }

    private static IModFile admittedMod(JarContents contents, String id, Object fabricMetadata) {
        var config = Config.inMemory();
        config.add("modLoader", "lowcodefml");
        config.add("loaderVersion", "[1,)");
        config.add("license", "MIT");
        config.add("properties", Map.of(LaunchpadImpl.FABRIC_METADATA, fabricMetadata));
        var mod = config.createSubConfig();
        mod.add("modId", id);
        mod.add("version", "1.6.0");
        config.add("mods", List.of(mod));
        return IModFile.create(contents,
                file -> new ModFileInfo((ModFile) file, new NightConfigWrapper(config), ignored -> {
                }, List.of()),
                IModFile.Type.MOD, ModFileDiscoveryAttributes.DEFAULT);
    }

    private static ModFile read(JarContents contents) {
        return (ModFile) ConnectorModFileReader.readModFile(contents, ModFileDiscoveryAttributes.DEFAULT);
    }

    private static JarContents rootJar(Path path, String id, String module) throws IOException {
        return fabricJar(path, """
                {"schemaVersion":1,"id":"%s","version":"1.0"}
                """.formatted(id), module);
    }

    private static JarContents fabricJar(Path path, String metadata, String module) throws IOException {
        Files.createDirectories(path.getParent());
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        if (module != null) {
            manifest.getMainAttributes().putValue("Automatic-Module-Name", module);
        }
        try (var out = new JarOutputStream(Files.newOutputStream(path), manifest)) {
            out.putNextEntry(new JarEntry("fabric.mod.json"));
            out.write(metadata.getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        return JarContents.ofPath(path);
    }
}
