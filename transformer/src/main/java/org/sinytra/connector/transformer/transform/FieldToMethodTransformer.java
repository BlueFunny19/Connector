package org.sinytra.connector.transformer.transform;

import java.util.ListIterator;
import java.util.Map;

import com.google.common.collect.ImmutableMap;
import com.mojang.logging.LogUtils;
import org.jetbrains.annotations.Nullable;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;

import org.sinytra.adapter.api.PatchResult;
import org.sinytra.connector.transformer.patch.ClassNodeTransformer;

public class FieldToMethodTransformer implements ClassNodeTransformer.ClassProcessor {
    private static final String BIOME = "net/minecraft/world/level/biome/Biome";
    private static final String BIOME_INFO = "net/neoforged/neoforge/common/world/ModifiableBiomeInfo";
    private static final String ATTRIBUTE_MAP = "Lnet/minecraft/world/attribute/EnvironmentAttributeMap;";

    public static final Map<String, Map<String, String>> REPLACEMENTS = ImmutableMap
            .<String, Map<String, String>>builder()
            // Extracted from net.neoforged.neoforge.coremods.NeoForgeCoreMod
            .put(BIOME, Map.of(
                    "climateSettings", "getModifiedClimateSettings",
                    "specialEffects", "getModifiedSpecialEffects",
                    "attributes", "getModifiedEnvironmentAttributes"))
            .put("net/minecraft/world/level/levelgen/structure/Structure", Map.of(
                    "settings", "getModifiedStructureSettings"))
            .put("net/minecraft/world/level/block/FlowerPotBlock", Map.of(
                    "potted", "getPotted"))
            .buildOrThrow();

    private static final Logger LOGGER = LogUtils.getLogger();

    @Override
    public PatchResult process(ClassNode node) {
        return processClass(node) ? PatchResult.APPLY : PatchResult.PASS;
    }

    @Nullable
    private static String getReplacementMethodName(String owner, String field) {
        Map<String, String> replacements = REPLACEMENTS.get(owner);
        return replacements != null ? replacements.get(field) : null;
    }

    private boolean processClass(ClassNode cls) {
        boolean replaced = false;
        for (MethodNode method : cls.methods) {
            for (ListIterator<AbstractInsnNode> iterator = method.instructions.iterator(); iterator.hasNext();) {
                AbstractInsnNode insn = iterator.next();
                if (!(insn instanceof FieldInsnNode fieldInsn)) {
                    continue;
                }
                if (fieldInsn.getOpcode() == Opcodes.GETFIELD) {
                    String methodName = getReplacementMethodName(fieldInsn.owner, fieldInsn.name);
                    if (methodName != null) {
                        LOGGER.trace("Replacing field getter {} to method {} in {}#{}", fieldInsn.name, methodName,
                                cls.name, method.name);
                        iterator.remove();
                        String getterDesc = "()" + fieldInsn.desc;
                        MethodInsnNode getterCall = new MethodInsnNode(Opcodes.INVOKEVIRTUAL, fieldInsn.owner,
                                methodName, getterDesc, false);
                        iterator.add(getterCall);
                        replaced = true;
                    }
                } else if (fieldInsn.getOpcode() == Opcodes.PUTFIELD && fieldInsn.owner.equals(BIOME)
                        && fieldInsn.name.equals("attributes") && fieldInsn.desc.equals(ATTRIBUTE_MAP)
                        // The raw field is initialized before NeoForge creates its snapshot.
                        && !(BIOME.equals(cls.name) && "<init>".equals(method.name))) {
                    iterator.remove();
                    // [biome, attributes] -> [modifiableBiomeInfo, attributes]
                    iterator.add(new InsnNode(Opcodes.SWAP));
                    iterator.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, BIOME, "modifiableBiomeInfo",
                            "()L" + BIOME_INFO + ";", false));
                    iterator.add(new InsnNode(Opcodes.SWAP));
                    iterator.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, BIOME_INFO, "connector$setAttributes",
                            "(" + ATTRIBUTE_MAP + ")V", false));
                    replaced = true;
                }
            }
        }
        return replaced;
    }
}
