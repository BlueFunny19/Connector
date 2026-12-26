package org.sinytra.connector.transformer.transform;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.fabricmc.loader.impl.MappingResolverImpl;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import net.neoforged.art.api.Transformer.ResourceEntry;

import org.sinytra.adapter.api.PatchResult;

class FieldToMethodTransformerTest {
    private static final String FLOWER_POT = "net/minecraft/class_2362";
    private static final String BLOCK = "Lnet/minecraft/class_2248;";
    private static final String WIDENER = "example.accesswidener";

    private final FieldToMethodTransformer transformer = new FieldToMethodTransformer(WIDENER,
            new MappingResolverImpl().getMap("mojang", "intermediary"));

    @Test
    void onlyRedirectsInstanceReadsOnTheMappedOwner() {
        var node = new ClassNode();
        var method = new MethodNode();
        node.methods.add(method);
        var foreign = new FieldInsnNode(Opcodes.GETFIELD, "example/Plant", "field_11101", BLOCK);
        var write = new FieldInsnNode(Opcodes.PUTFIELD, FLOWER_POT, "field_11101", BLOCK);
        method.instructions.add(new FieldInsnNode(Opcodes.GETFIELD, FLOWER_POT, "field_11101", BLOCK));
        method.instructions.add(foreign);
        method.instructions.add(write);

        assertEquals(PatchResult.APPLY, transformer.process(node));

        var getter = assertInstanceOf(MethodInsnNode.class, method.instructions.getFirst());
        assertEquals("getPotted", getter.name);
        assertEquals("()" + BLOCK, getter.desc);
        assertSame(foreign, getter.getNext());
        assertSame(write, method.instructions.getLast());
    }

    @Test
    void retainsUnrelatedFieldAndMethodAccessWideners() {
        String source = """
                accessWidener v2 intermediary
                accessible field net/minecraft/class_2362 field_11101 Lnet/minecraft/class_2248;
                accessible field example/Plant field_11101 Lnet/minecraft/class_2248;
                accessible method net/minecraft/class_2362 field_11101 ()V
                """;
        var entry = ResourceEntry.create(WIDENER, 0L, source.getBytes(UTF_8));

        String result = new String(transformer.process(entry).getData(), UTF_8).replace('\t', ' ');
        assertFalse(result.contains("field net/minecraft/class_2362 field_11101"));
        assertTrue(result.contains("field example/Plant field_11101"));
        assertTrue(result.contains("method net/minecraft/class_2362 field_11101"));
    }
}
