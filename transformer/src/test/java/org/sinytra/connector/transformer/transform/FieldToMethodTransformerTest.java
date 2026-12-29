package org.sinytra.connector.transformer.transform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import org.sinytra.adapter.api.PatchResult;

class FieldToMethodTransformerTest {
    private static final String FLOWER_POT = "net/minecraft/world/level/block/FlowerPotBlock";
    private static final String BLOCK = "Lnet/minecraft/world/level/block/Block;";
    private static final String BIOME = "net/minecraft/world/level/biome/Biome";
    private static final String BIOME_INFO = "net/neoforged/neoforge/common/world/ModifiableBiomeInfo";
    private static final String ATTRIBUTE_MAP = "Lnet/minecraft/world/attribute/EnvironmentAttributeMap;";

    private final FieldToMethodTransformer transformer = new FieldToMethodTransformer();

    @Test
    void onlyRedirectsInstanceReadsOnTheMappedOwner() {
        var node = new ClassNode();
        var method = new MethodNode();
        node.methods.add(method);
        var foreign = new FieldInsnNode(Opcodes.GETFIELD, "example/Plant", "potted", BLOCK);
        var write = new FieldInsnNode(Opcodes.PUTFIELD, FLOWER_POT, "potted", BLOCK);
        method.instructions.add(new FieldInsnNode(Opcodes.GETFIELD, FLOWER_POT, "potted", BLOCK));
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
    void biomeReadsAndWritesUseNeoForgeEnvironmentChanges() {
        var node = new ClassNode();
        node.name = "example/BiomeModifier";
        var method = new MethodNode();
        // Mod constructors can write to a fully initialized biome passed as an argument.
        method.name = "<init>";
        node.methods.add(method);
        method.instructions.add(new FieldInsnNode(Opcodes.PUTFIELD, BIOME, "attributes", ATTRIBUTE_MAP));
        method.instructions.add(new FieldInsnNode(Opcodes.GETFIELD, BIOME, "attributes", ATTRIBUTE_MAP));

        assertEquals(PatchResult.APPLY, transformer.process(node));

        var swap = method.instructions.getFirst();
        assertEquals(Opcodes.SWAP, swap.getOpcode());
        var info = assertInstanceOf(MethodInsnNode.class, swap.getNext());
        assertEquals(Opcodes.INVOKEVIRTUAL, info.getOpcode());
        assertEquals(BIOME, info.owner);
        assertEquals("modifiableBiomeInfo", info.name);
        assertEquals("()L" + BIOME_INFO + ";", info.desc);
        assertEquals(Opcodes.SWAP, info.getNext().getOpcode());
        var setter = assertInstanceOf(MethodInsnNode.class, info.getNext().getNext());
        assertEquals(Opcodes.INVOKEVIRTUAL, setter.getOpcode());
        assertEquals(BIOME_INFO, setter.owner);
        assertEquals("connector$setAttributes", setter.name);
        assertEquals("(" + ATTRIBUTE_MAP + ")V", setter.desc);
        var getter = assertInstanceOf(MethodInsnNode.class, setter.getNext());
        assertEquals(Opcodes.INVOKEVIRTUAL, getter.getOpcode());
        assertEquals(BIOME, getter.owner);
        assertEquals("getModifiedEnvironmentAttributes", getter.name);
        assertEquals("()" + ATTRIBUTE_MAP, getter.desc);
    }

    @Test
    void keepsTheRawWriteDuringBiomeConstruction() {
        var node = new ClassNode();
        node.name = BIOME;
        var constructor = new MethodNode();
        constructor.name = "<init>";
        node.methods.add(constructor);
        var write = new FieldInsnNode(Opcodes.PUTFIELD, BIOME, "attributes", ATTRIBUTE_MAP);
        constructor.instructions.add(write);

        assertEquals(PatchResult.PASS, transformer.process(node));
        assertSame(write, constructor.instructions.getFirst());
    }
}
