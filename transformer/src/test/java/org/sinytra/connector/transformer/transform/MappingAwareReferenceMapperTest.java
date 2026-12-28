package org.sinytra.connector.transformer.transform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import net.fabricmc.loader.impl.MappingResolverImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.sinytra.connector.transformer.jar.IntermediateMapping;
import org.sinytra.connector.transformer.patch.ConnectorRefmapHolder;
import org.sinytra.connector.transformer.transform.MappingAwareReferenceMapper.SimpleRefmap;

class MappingAwareReferenceMapperTest {
    private static final MappingAwareReferenceMapper MAPPER = new MappingAwareReferenceMapper(
            new MappingResolverImpl().getCurrentMap("intermediary"), IntermediateMapping.get("intermediary"));

    @Test
    void resolvesReusedNamesWithAndWithoutOwners() {
        var entries = Map.of(
                "sleep", "Lnet/minecraft/class_3218;field_28859:Lnet/minecraft/class_5838;",
                "block", "Lnet/minecraft/class_1802;field_28859:Lnet/minecraft/class_1792;",
                "sleepShort", "field_28859:Lnet/minecraft/class_5838;",
                "blockShort", "field_28859:Lnet/minecraft/class_1792;",
                "empty", "Lnet/minecraft/class_1799;method_7960()Z");
        var refmap = new SimpleRefmap(Map.of("Example", entries), Map.of());
        var result = MAPPER.remap(refmap, Map.of()).mappings.get("Example");

        String status = "sleepStatus:Lnet/minecraft/server/players/SleepStatus;";
        String block = "DEEPSLATE_BRICKS:Lnet/minecraft/world/item/Item;";
        assertEquals("Lnet/minecraft/server/level/ServerLevel;" + status, result.get("sleep"));
        assertEquals("Lnet/minecraft/world/item/Items;" + block, result.get("block"));
        assertEquals(status, result.get("sleepShort"));
        assertEquals(block, result.get("blockShort"));
        assertEquals("Lnet/minecraft/world/item/ItemStack;isEmpty()Z", result.get("empty"));
    }

    @Test
    void closesClasspathJarsAndCopiesRelocatedEntries(@TempDir Path directory) throws IOException {
        Path input = directory.resolve("mod.jar");
        Path invalid = Files.writeString(directory.resolve("invalid.jar"), "invalid");
        Path library = directory.resolve("library.jar");
        String name = "test.refmap.json";
        try (var source = FileSystems.newFileSystem(input, Map.of("create", "true"));
                var resources = FileSystems.newFileSystem(library, Map.of("create", "true"))) {
            Files.createFile(source.getPath("marker"));
            Files.writeString(resources.getPath(name), """
                    {
                      "mappings": {"Example": {"empty": "method_7960()Z"}},
                      "data": {"named:intermediary": {"Example": {"empty": "method_7960()Z"}}}
                    }
                    """);
        }

        var content = RefmapRemapper.findRefmapOnClasspath(name, List.of(input, invalid, library));
        var result = RefmapRemapper.processRefmaps(input, List.of(name), MAPPER, Map.of(name, content));
        Files.delete(library);

        var holder = new ConnectorRefmapHolder(result.merged(), result.files());
        holder.copyEntries("Example", "Moved");
        assertEquals("isEmpty()Z", holder.remap("Moved", "empty"));

        var refmap = result.files().get(name);
        assertEquals("isEmpty()Z", refmap.mappings.get("Moved").get("empty"));
        assertEquals("isEmpty()Z", refmap.data.get("mojang").get("Moved").get("empty"));
        assertFalse(refmap.data.containsKey("named:intermediary"));
    }
}
