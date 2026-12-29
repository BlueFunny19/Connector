package org.sinytra.connector.service.coremod;

import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

import com.google.common.collect.ImmutableMap;
import com.google.common.collect.ImmutableMap.Builder;
import com.mojang.logging.LogUtils;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.slf4j.Logger;

import net.neoforged.neoforgespi.transformation.ClassProcessorIds;
import net.neoforged.neoforgespi.transformation.ProcessorName;
import net.neoforged.neoforgespi.transformation.SimpleClassProcessor;
import net.neoforged.neoforgespi.transformation.SimpleTransformationContext;

import org.sinytra.connector.api.Constants;

public class ConnectorClassProcessor extends SimpleClassProcessor {
    public static final ProcessorName ID = new ProcessorName(Constants.CONNECTOR_MODID, "class_coremod");
    private static final Logger LOGGER = LogUtils.getLogger();

    private static final Map<Target, Consumer<ClassNode>> SUBPROCESSORS;

    static {
        ImmutableMap.Builder<Target, Consumer<ClassNode>> builder = new Builder<>();

        builder.put(
                new Target("net.minecraft.client.KeyMapping"),
                input -> {
                    FieldNode field = input.fields.stream().filter(f -> f.name.equals("MAP")).findFirst().orElse(null);
                    if (field != null) {
                        int index = input.fields.indexOf(field);
                        // Preserve the vanilla map's field order for reflective lookups.
                        // See https://github.com/Sinytra/Connector/issues/723
                        input.fields.add(index,
                                new FieldNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL, "MAP",
                                        "Ljava/util/Map;", null, null));

                        LOGGER.debug("Added field for KeyMapping#MAP at index {}", index + 1);
                    }
                });

        builder.put(
                new Target("net.minecraft.world.item.CreativeModeTab"),
                input -> {
                    String vanillaParameters = "(Lnet/minecraft/world/item/CreativeModeTab$Row;I"
                            + "Lnet/minecraft/world/item/CreativeModeTab$Type;Lnet/minecraft/network/chat/Component;"
                            + "Ljava/util/function/Supplier;Lnet/minecraft/world/item/CreativeModeTab$DisplayItemsGenerator;";
                    MethodVisitor method = input.visitMethod(
                            Opcodes.ACC_PUBLIC, "<init>", vanillaParameters + ")V", null, null);
                    method.visitCode();

                    method.visitVarInsn(Opcodes.ALOAD, 0);
                    // row
                    method.visitVarInsn(Opcodes.ALOAD, 1);
                    // column
                    method.visitVarInsn(Opcodes.ILOAD, 2);
                    // type
                    method.visitVarInsn(Opcodes.ALOAD, 3);
                    // displayName
                    method.visitVarInsn(Opcodes.ALOAD, 4);
                    // iconGenerator
                    method.visitVarInsn(Opcodes.ALOAD, 5);
                    // displayItemsGenerator
                    method.visitVarInsn(Opcodes.ALOAD, 6);
                    // scrollerSpriteLocation
                    method.visitInsn(Opcodes.ACONST_NULL);
                    // hasSearchBar
                    String type = input.name + "$Type";
                    method.visitFieldInsn(Opcodes.GETSTATIC, type, "SEARCH", "L" + type + ";");
                    method.visitVarInsn(Opcodes.ALOAD, 3);
                    method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Enum", "equals", "(Ljava/lang/Object;)Z",
                            false);
                    // searchBarWidth
                    method.visitLdcInsn(89);
                    // labelColor
                    method.visitLdcInsn(0xFF404040);
                    // tabsBefore and tabsAfter
                    method.visitMethodInsn(Opcodes.INVOKESTATIC, "java/util/List", "of", "()Ljava/util/List;", true);
                    method.visitInsn(Opcodes.DUP);
                    method.visitMethodInsn(
                            Opcodes.INVOKESPECIAL,
                            input.name,
                            "<init>",
                            vanillaParameters
                                    + "Lnet/minecraft/resources/Identifier;ZIILjava/util/List;Ljava/util/List;)V",
                            false);
                    method.visitInsn(Opcodes.RETURN);
                    method.visitEnd();

                    LOGGER.debug("Injected vanilla CreativeModeTab constructor");
                });

        builder.put(new Target("net.minecraft.client.particle.ParticleResources"),
                input -> addOriginalSyntheticField(input, "providers", "Lit/unimi/dsi/fastutil/ints/Int2ObjectMap;"));

        SUBPROCESSORS = builder.build();
    }

    @Override
    public ProcessorName name() {
        return ID;
    }

    @Override
    public Set<Target> targets() {
        return SUBPROCESSORS.keySet();
    }

    @Override
    public void transform(ClassNode input, SimpleTransformationContext context) {
        Consumer<ClassNode> processor = Objects
                .requireNonNull(SUBPROCESSORS.get(new Target(context.type().getClassName())));

        processor.accept(input);
    }

    @Override
    public Set<ProcessorName> runsBefore() {
        return Set.of(ClassProcessorIds.MIXIN);
    }

    @Override
    public Set<ProcessorName> runsAfter() {
        return Set.of(ClassProcessorIds.COMPUTING_FRAMES);
    }

    private static void addOriginalSyntheticField(ClassNode input, String name, String desc) {
        // Retain access changes from ATs/AWs, except final so the mixin can initialize this field.
        FieldNode field = input.fields.stream().filter(f -> f.name.equals(name)).findFirst().orElse(null);
        int access = field == null ? Opcodes.ACC_PUBLIC : field.access;
        input.visitField((access & ~Opcodes.ACC_FINAL) | Opcodes.ACC_SYNTHETIC, name, desc, null, null).visitEnd();
        LOGGER.debug("Added field {} to class {}", name, input.name);
    }
}
