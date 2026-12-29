package org.sinytra.connector.transformer.transform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.sinytra.adapter.util.AdapterUtil.getAnnotation;
import static org.sinytra.adapter.util.AdapterUtil.getAnnotationValue;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.Shadow;

import org.sinytra.adapter.api.PatchResult;
import org.sinytra.adapter.model.constant.MixinAnnotations;
import org.sinytra.connector.transformer.patch.ConnectorRefmapHolder;
import org.sinytra.connector.transformer.patch.SimpleRefmap;

class AccessorRedirectTransformerTest {
    private static final String BIOME = "net/minecraft/world/level/biome/Biome";
    private static final String TYPE = "Lnet/minecraft/world/attribute/EnvironmentAttributeMap;";
    private static final String GETTER = "getModifiedEnvironmentAttributes";
    private final AccessorRedirectTransformer transformer = new AccessorRedirectTransformer(
            new ConnectorRefmapHolder(new SimpleRefmap(), Map.of()));

    @Test
    void redirectsOnlyInstanceGettersAndPreservesExternalCallSites() {
        var node = mixin(BIOME);
        var read = accessor(node, "readBiomeAttributes", "()" + TYPE, 0);
        var write = accessor(node, "setAttributes", "(" + TYPE + ")V", 0);
        var other = accessor(node, "getStaticAttributes", "()" + TYPE, Opcodes.ACC_STATIC);

        assertEquals(PatchResult.APPLY, transformer.process(node));
        assertEquals("readBiomeAttributes", read.name);
        assertNull(getAnnotation(read.visibleAnnotations, MixinAnnotations.ACCESSOR));
        var invoker = getAnnotation(read.visibleAnnotations, MixinAnnotations.INVOKER);
        assertNotNull(invoker);
        assertEquals(GETTER, getAnnotationValue(invoker, "value"));
        assertEquals(Boolean.FALSE, getAnnotationValue(invoker, "remap"));
        assertNotNull(getAnnotation(write.visibleAnnotations, MixinAnnotations.ACCESSOR));
        assertNotNull(getAnnotation(other.visibleAnnotations, MixinAnnotations.ACCESSOR));
    }

    @Test
    void avoidsRecursivelyInvokingTheSameMethod() {
        var node = mixin(BIOME);
        var same = accessor(node, GETTER, "()" + TYPE, 0);
        assertEquals(PatchResult.APPLY, transformer.process(node));
        assertTrue((same.access & Opcodes.ACC_SYNTHETIC) != 0);
        assertNotNull(getAnnotation(same.visibleAnnotations, Type.getDescriptor(Shadow.class)));
        assertNull(getAnnotation(same.visibleAnnotations, MixinAnnotations.INVOKER));
    }

    @Test
    void ignoresOtherOwnersAndMultiTargetMixins() {
        for (var node : new ClassNode[]{mixin("example/Other"), mixin(BIOME, "example/Other")}) {
            var read = accessor(node, "getAttributes", "()" + TYPE, 0);
            assertEquals(PatchResult.PASS, transformer.process(node));
            assertNotNull(getAnnotation(read.visibleAnnotations, MixinAnnotations.ACCESSOR));
        }
    }

    private static ClassNode mixin(String... targets) {
        var node = new ClassNode();
        node.name = "example/Mixin";
        var annotation = node.visitAnnotation(MixinAnnotations.MIXIN, false);
        var types = annotation.visitArray("value");
        for (String target : targets) {
            types.visit(null, Type.getObjectType(target));
        }
        types.visitEnd();
        annotation.visitEnd();
        return node;
    }

    private static MethodNode accessor(ClassNode node, String name, String desc, int flags) {
        var method = new MethodNode(Opcodes.ACC_PUBLIC | flags, name, desc, null, null);
        var annotation = method.visitAnnotation(MixinAnnotations.ACCESSOR, true);
        annotation.visit("value", "attributes");
        annotation.visitEnd();
        node.methods.add(method);
        return method;
    }
}
