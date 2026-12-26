package org.sinytra.connector.transformer.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import net.neoforged.art.api.Transformer;
import net.neoforged.fml.loading.toposort.CyclePresentException;

import org.sinytra.adapter.api.MethodPatch;
import org.sinytra.connector.transformer.api.TransformerPlugin;
import org.sinytra.connector.transformer.api.TransformerRegistrar.OrderingHint;

class PluginManagerTest {
    private record Step(String name) implements Transformer {
    }

    @Test
    void discoversBuiltinPluginOnTheClasspath() {
        assertEquals("version", PluginManager.load("version").cacheVersion());
    }

    @Test
    void respectsExplicitOrderThenPriorityAndNames() {
        var registrar = new TransformerRegistrarImpl();
        var first = new Step("first");
        var second = new Step("second");
        var third = new Step("third");
        var last = new Step("last");

        registrar.register("c", null, null, OrderingHint.EARLY, first);
        registrar.registerAfter("b", Set.of("optional:absent"), third);
        registrar.registerBefore("a", Set.of("d"), second);
        registrar.register("d", null, Set.of("b"), OrderingHint.EARLY, last);

        assertEquals(List.of(first, second, third, last), registrar.getSortedTransformers());
    }

    @Test
    void reportsDuplicateRegistrationAndDependencyCycles() {
        TransformerPlugin first = () -> "plugin";
        TransformerPlugin second = () -> "plugin";
        assertThrows(IllegalStateException.class, () -> new PluginManager(List.of(first, second), "version"));

        var registrar = new TransformerRegistrarImpl();
        registrar.registerAfter("a", Set.of("b"), new Step("a"));
        registrar.registerAfter("b", Set.of("a"), new Step("b"));
        assertThrows(IllegalStateException.class, () -> registrar.register("a", new Step("duplicate")));
        assertThrows(CyclePresentException.class, registrar::getSortedTransformers);
    }

    @Test
    void equalPriorityPatchesRetainRegistrationOrder() {
        var registrar = new PatchRegistrarImpl();
        var first = MethodPatch.builder().targetClass("example/First").build();
        var second = MethodPatch.builder().targetClass("example/Second").build();
        var third = MethodPatch.builder().targetClass("example/Third").build();
        var last = MethodPatch.builder().targetClass("example/Last").build();

        registrar.add(List.of(second, third));
        registrar.add(last);
        registrar.add(10, first);

        assertEquals(List.of(first, second, third, last), registrar.getSortedPatches());
    }
}
