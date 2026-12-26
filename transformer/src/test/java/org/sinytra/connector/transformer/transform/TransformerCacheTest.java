package org.sinytra.connector.transformer.transform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TransformerCacheTest {
    @TempDir
    Path directory;

    @Test
    void reusesExistingOutputOnlyForTheSameInputAndVersion() throws IOException {
        Path input = Files.writeString(directory.resolve("input.jar"), "first");
        Path output = directory.resolve("output.jar");
        TransformerUtil.cache(input, output, () -> Files.copy(input, output), "client");

        assertTrue(TransformerUtil.getCached(input, output, "client").isUpToDate());
        TransformerUtil.cache(input, output, () -> fail("Unexpected cache miss"), "client");
        assertFalse(TransformerUtil.getCached(input, output, "server").isUpToDate());

        TransformerUtil.cache(input, output, () -> Files.copy(input, output), "server");
        Files.writeString(input, "second");
        TransformerUtil.cache(input, output, () -> Files.copy(input, output), "server");

        assertEquals("second", Files.readString(output));
        Files.delete(output);
        assertFalse(TransformerUtil.getCached(input, output, "server").isUpToDate());
    }

    @Test
    void repairsDamagedOutputEvenWhenItsSizeIsUnchanged() throws IOException {
        Path input = Files.writeString(directory.resolve("input.jar"), "correct");
        Path output = directory.resolve("output.jar");
        TransformerUtil.cache(input, output, () -> Files.copy(input, output), "client");
        Files.writeString(output, "damaged");

        TransformerUtil.cache(input, output, () -> Files.copy(input, output), "client");

        assertEquals("correct", Files.readString(output));
        assertTrue(TransformerUtil.getCached(input, output, "client").isUpToDate());
    }

    @Test
    void invalidBytesInChecksumTriggerARebuild() throws IOException {
        Path input = Files.writeString(directory.resolve("input.jar"), "test");
        Path output = directory.resolve("output.jar");
        TransformerUtil.cache(input, output, () -> Files.copy(input, output), "client");

        Files.write(directory.resolve("output.jar.input"), new byte[]{(byte) 0xff});

        assertFalse(TransformerUtil.getCached(input, output, "client").isUpToDate());
    }

    @Test
    void optionalAdapterJarIsCheckedEvenWhenModInputsAreUnchanged() throws IOException {
        Path input = Files.writeString(directory.resolve("input.jar"), "mod");
        Path output = directory.resolve("output.jar");
        Path generated = directory.resolve("generated.jar");
        var companion = TransformerUtil.getCached(null, generated, "client");
        var mod = TransformerUtil.getCached(input, output, "client", companion);

        Files.writeString(output, "transformed");
        mod.save();
        assertTrue(TransformerUtil.getCached(input, output, "client", companion).isUpToDate());

        Files.writeString(generated, "adapter");
        companion.save();
        mod.save();
        var valid = TransformerUtil.getCached(null, generated, "client");
        assertTrue(TransformerUtil.getCached(input, output, "client", valid).isUpToDate());

        Files.writeString(generated, "damaged");
        var damaged = TransformerUtil.getCached(null, generated, "client");
        assertFalse(TransformerUtil.getCached(input, output, "client", damaged).isUpToDate());

        Files.writeString(generated, "adapter");
        companion.save();
        mod.save();
        Files.delete(generated);
        var missing = TransformerUtil.getCached(null, generated, "client");
        assertFalse(TransformerUtil.getCached(input, output, "client", missing).isUpToDate());
    }

    @Test
    void interruptedRewriteDoesNotReuseTheLastChecksum() throws IOException {
        Path input = Files.writeString(directory.resolve("input.jar"), "success");
        Path output = directory.resolve("output.jar");
        TransformerUtil.cache(input, output, () -> Files.copy(input, output), "server");

        Files.delete(output);
        assertFalse(TransformerUtil.getCached(input, output, "server").isUpToDate());
        Files.writeString(output, "partial");
        assertFalse(TransformerUtil.getCached(input, output, "server").isUpToDate());
    }
}
