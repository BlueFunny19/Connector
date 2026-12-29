package org.sinytra.connector.transformer.jar;

import java.util.Set;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

import net.neoforged.neoforgespi.transformation.ClassProcessorIds;
import net.neoforged.neoforgespi.transformation.ProcessorName;
import net.neoforged.neoforgespi.transformation.SimpleClassProcessor;
import net.neoforged.neoforgespi.transformation.SimpleTransformationContext;

public final class PiglinBarterClassProcessor extends SimpleClassProcessor {
    private static final Set<Target> TARGETS = Set.of(new Target("net.minecraft.world.entity.monster.piglin.PiglinAi"));
    private static final String ITEM_STACK = "net/minecraft/world/item/ItemStack";

    @Override
    public ProcessorName name() {
        return new ProcessorName("connector", "piglin_barter");
    }

    @Override
    public Set<Target> targets() {
        return TARGETS;
    }

    @Override
    public Set<ProcessorName> runsBefore() {
        return Set.of(ClassProcessorIds.MIXIN);
    }

    @Override
    public Set<ProcessorName> runsAfter() {
        return Set.of(ClassProcessorIds.COMPUTING_FRAMES);
    }

    @Override
    public void transform(ClassNode input, SimpleTransformationContext context) {
        // Keep NeoForge's isPiglinCurrency invocation in isBarterCurrency for native mixins.
        // Only the default item extension calls this separate vanilla predicate.
        var hook = new MethodNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC,
                "connector$isBarterCurrency", "(L" + ITEM_STACK + ";)Z", null, null);
        hook.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
        hook.instructions.add(new FieldInsnNode(
                Opcodes.GETSTATIC, input.name, "BARTERING_ITEM", "Lnet/minecraft/world/item/Item;"));
        hook.instructions.add(new MethodInsnNode(
                Opcodes.INVOKEVIRTUAL, ITEM_STACK, "is", "(Ljava/lang/Object;)Z", false));
        hook.instructions.add(new InsnNode(Opcodes.IRETURN));
        hook.maxStack = 2;
        hook.maxLocals = 1;
        input.methods.add(hook);
    }
}
