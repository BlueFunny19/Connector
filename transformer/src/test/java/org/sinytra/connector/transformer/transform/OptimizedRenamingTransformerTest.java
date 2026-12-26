package org.sinytra.connector.transformer.transform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.objectweb.asm.Opcodes.ACC_PUBLIC;
import static org.objectweb.asm.Opcodes.ACC_STATIC;
import static org.objectweb.asm.Opcodes.GETSTATIC;
import static org.objectweb.asm.Opcodes.INVOKEVIRTUAL;
import static org.objectweb.asm.Opcodes.IRETURN;
import static org.objectweb.asm.Opcodes.V21;

import java.io.IOException;
import java.util.Map;

import net.fabricmc.loader.impl.MappingResolverImpl;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;

import net.neoforged.art.api.ClassProvider;
import net.neoforged.art.api.Transformer.ClassEntry;

import org.sinytra.connector.transformer.jar.IntermediateMapping;

class OptimizedRenamingTransformerTest {
    private static final String STACK = "net/minecraft/class_1799";
    private static final String MAPPED_STACK = "net/minecraft/world/item/ItemStack";
    private static final String EXAMPLE = "example/StackCheck";

    @Test
    void rewritesIntermediaryBytecodeAndPreservesMultiReleaseEntries() throws IOException {
        var mappings = new MappingResolverImpl().getCurrentMap("intermediary");
        var flat = new IntermediateMapping(Map.of(STACK, MAPPED_STACK, "method_7960", "isEmpty"), Map.of());

        try (var provider = ClassProvider.builder().build()) {
            var remapper = new OptimizedRenamingTransformer.MixinAwareEnhancedRemapper(provider, mappings, flat,
                    message -> {
                    });
            var transformer = new OptimizedRenamingTransformer(remapper, true);
            ClassEntry input = ClassEntry.create(EXAMPLE, 42L, stackCheck(), 21);
            ClassEntry output = transformer.process(input);

            assertEquals(input.getName(), output.getName());
            assertEquals(input.getTime(), output.getTime());

            ClassNode result = new ClassNode();
            new ClassReader(output.getData()).accept(result, 0);
            var instructions = result.methods.getFirst().instructions;
            var field = (FieldInsnNode) instructions.getFirst();
            var method = (MethodInsnNode) field.getNext();

            assertEquals(MAPPED_STACK, field.owner);
            assertEquals("EMPTY", field.name);
            assertEquals("L" + MAPPED_STACK + ";", field.desc);
            assertEquals(MAPPED_STACK, method.owner);
            assertEquals("isEmpty", method.name);
            assertEquals("()Z", method.desc);

            // A mod-defined field stays named even if its owner has a mapping.
            assertEquals("L" + MAPPED_STACK + ";custom:I", result.fields.getFirst().value);
            assertEquals("minecraft:full", result.fields.get(1).value);
            assertEquals("L" + MAPPED_STACK + ";isEmpty()Z", result.fields.get(2).value);
            assertEquals("([L" + MAPPED_STACK + ";I)[[L" + MAPPED_STACK + ";", result.fields.get(3).value);
        }
    }

    private static byte[] stackCheck() {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(V21, ACC_PUBLIC, EXAMPLE, null, "java/lang/Object", null);
        writer.visitField(ACC_PUBLIC | ACC_STATIC, "target", "Ljava/lang/String;", null, "L" + STACK + ";custom:I")
                .visitEnd();

        // Chunky stores this resource ID alongside other constant strings.
        writer.visitField(ACC_PUBLIC | ACC_STATIC, "status", "Ljava/lang/String;", null, "minecraft:full").visitEnd();
        writer.visitField(ACC_PUBLIC | ACC_STATIC, "selector", "Ljava/lang/String;", null,
                "L" + STACK + ";method_7960()Z").visitEnd();
        writer.visitField(ACC_PUBLIC | ACC_STATIC, "arrays", "Ljava/lang/String;", null,
                "([L" + STACK + ";I)[[L" + STACK + ";").visitEnd();

        // Equivalent to ItemStack.EMPTY.isEmpty() in a distributed Fabric mod.
        var method = writer.visitMethod(ACC_PUBLIC | ACC_STATIC, "check", "()Z", null, null);
        method.visitCode();
        method.visitFieldInsn(GETSTATIC, STACK, "field_8037", "L" + STACK + ";");
        method.visitMethodInsn(INVOKEVIRTUAL, STACK, "method_7960", "()Z", false);
        method.visitInsn(IRETURN);
        method.visitMaxs(1, 0);
        method.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }
}
