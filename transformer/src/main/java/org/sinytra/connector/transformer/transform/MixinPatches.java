package org.sinytra.connector.transformer.transform;

import java.util.List;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import org.sinytra.adapter.api.MethodPatch;
import org.sinytra.adapter.api.PatchResult;
import org.sinytra.adapter.model.constant.MixinAnnotations;

public class MixinPatches {
    public static List<MethodPatch> getPriorityPatches() {
        return List.of(
                MethodPatch.builder()
                        .targetClass("net/minecraft/world/item/ItemStack")
                        .targetMethod("useOn")
                        .targetInjectionPoint("INVOKE",
                                "Lnet/minecraft/world/item/ItemStack;getItem()Lnet/minecraft/world/item/Item;")
                        // Adapter derives callback parameters from the new target's descriptor.
                        .modifyTarget("connector_useOn(Lnet/minecraft/world/item/context/UseOnContext;)"
                                + "Lnet/minecraft/world/InteractionResult;")
                        .replaceInjectionPoint("RETURN", null)
                        .build(),
                MethodPatch.builder()
                        .targetClass("net/minecraft/client/Minecraft")
                        .targetMethod("<init>")
                        .targetInjectionPoint(
                                "Lnet/fabricmc/loader/impl/game/minecraft/Hooks;startClient(Ljava/io/File;Ljava/lang/Object;)V")
                        .modifyInjectionPoint("Ljava/lang/Thread;currentThread()Ljava/lang/Thread;")
                        .build(),
                MethodPatch.builder()
                        .targetClass("net/minecraft/server/Main")
                        .targetMethod("main([Ljava/lang/String;)V")
                        .targetInjectionPoint(
                                "Lnet/fabricmc/loader/impl/game/minecraft/Hooks;startServer(Ljava/io/File;Ljava/lang/Object;)V")
                        .modifyInjectionPoint("Lnet/neoforged/neoforge/server/loading/ServerModLoader;load()V")
                        .build(),

                // The bridge casts NeoForge's LevelReader to Level and swaps the beacon and block positions.
                MethodPatch.builder()
                        .targetClass("net/minecraft/world/level/block/entity/BeaconBlockEntity")
                        .targetMethod("tick")
                        .targetInjectionPoint("INVOKE", "Lnet/minecraft/world/item/DyeColor;getTextureDiffuseColor()I")
                        .modifyStatic(false)
                        .extractMixin("net/neoforged/neoforge/common/extensions/IBlockExtension")
                        .modifyTarget("connector_getTextureDiffuseColor(Lnet/minecraft/world/item/DyeColor;"
                                + "Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;"
                                + "Lnet/minecraft/core/BlockPos;)I")
                        .modifyInjectionPoint("INVOKE", "Lnet/minecraft/world/item/DyeColor;getTextureDiffuseColor()I")
                        .build());
    }

    public static List<MethodPatch> getPatches() {
        return List.of(
                MethodPatch.builder()
                        .targetClass("net/minecraft/client/KeyMapping")
                        .targetMethod("set")
                        .targetInjectionPoint("TAIL", null)
                        .modifyInjectionPoint("INVOKE", "Lnet/minecraft/client/KeyMapping;setDown(Z)V")
                        .build(),
                MethodPatch.builder()
                        .targetClass("net/minecraft/client/KeyMapping")
                        .targetMethod("click")
                        .targetInjectionPoint("TAIL", null)
                        .modifyInjectionPoint("FIELD", "Lnet/minecraft/client/KeyMapping;clickCount:I")
                        .build(),
                MethodPatch.builder()
                        .targetClass("net/minecraft/world/level/block/piston/PistonStructureResolver")
                        .targetMethod("isSticky")
                        .modifyTarget("canStickTo(Lnet/minecraft/world/level/block/state/BlockState;)Z")
                        .modifyStatic(false) // TODO Should be automatic
                        .extractMixin("net/neoforged/neoforge/common/extensions/IBlockStateExtension")
                        .build(),
                MethodPatch.builder()
                        .targetClass("net/minecraft/world/entity/LivingEntity")
                        .targetMethod("baseTick")
                        .targetInjectionPoint(
                                "Lnet/minecraft/world/entity/LivingEntity;isEyeInFluid(Lnet/minecraft/tags/TagKey;)Z")
                        .modifyTarget("onLivingBreathe(Lnet/minecraft/world/entity/LivingEntity;II)V")
                        .modifyInjectionPoint("Lnet/neoforged/neoforge/fluids/FluidType;isAir()Z")
                        .extractMixin("net/neoforged/neoforge/common/CommonHooks")
                        .build(),
                MethodPatch.builder()
                        .targetClass("net/minecraft/world/entity/LivingEntity")
                        .targetMethod("goDownInWater()V")
                        .targetConstant(-0.03999999910593033D)
                        .extractMixin("net/neoforged/neoforge/common/extensions/ILivingEntityExtension")
                        .modifyTarget("sinkInFluid(Lnet/neoforged/neoforge/fluids/FluidType;)V")
                        .build(),
                MethodPatch.builder()
                        .targetClass("net/minecraft/world/entity/LivingEntity")
                        .targetMethod("updateFallFlying")
                        .targetInjectionPoint("INVOKE",
                                "Lnet/minecraft/world/item/ItemStack;hurtAndBreak(ILnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/entity/EquipmentSlot;)V")
                        .extractMixin("net/minecraft/world/item/ElytraItem")
                        .modifyTarget(
                                "elytraFlightTick(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/LivingEntity;I)Z")
                        .build(),
                // Move redirectors of Map.put to KeyMappingLookup.put
                MethodPatch.builder()
                        .targetClass("net/minecraft/client/KeyMapping")
                        .targetMethod("resetMapping()V")
                        .targetInjectionPoint(
                                "Ljava/util/Map;put(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;")
                        .modifyInjectionPoint(
                                "Lnet/neoforged/neoforge/client/settings/KeyMappingLookup;put(Lcom/mojang/blaze3d/platform/InputConstants$Key;Lnet/minecraft/client/KeyMapping;)V")
                        .targetMixinType(MixinAnnotations.REDIRECT)
                        .transform(context -> {
                            MethodNode methodNode = context.methodNode();
                            for (AbstractInsnNode insn : methodNode.instructions) {
                                if (insn.getOpcode() == Opcodes.ARETURN) {
                                    methodNode.instructions.insertBefore(insn, new InsnNode(Opcodes.POP));
                                    methodNode.instructions.set(insn, new InsnNode(Opcodes.RETURN));
                                } else if (insn instanceof MethodInsnNode minsn && minsn.name.equals("put")
                                        && minsn.desc
                                                .equals("(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;")) {
                                    minsn.owner = "net/neoforged/neoforge/client/settings/KeyMappingLookup";
                                    minsn.desc = "(Lcom/mojang/blaze3d/platform/InputConstants$Key;Lnet/minecraft/client/KeyMapping;)V";
                                    minsn.itf = false;
                                    minsn.setOpcode(Opcodes.INVOKEVIRTUAL);
                                    methodNode.instructions.insert(minsn, new InsnNode(Opcodes.ACONST_NULL));
                                }
                            }
                            methodNode.desc = Type.getMethodDescriptor(Type.VOID_TYPE,
                                    Type.getArgumentTypes(methodNode.desc));
                            return PatchResult.APPLY;
                        })
                        .build(),
                // NeoForge moves this behaviour out completely with no viable replacement, so we disable it for now
                MethodPatch.builder()
                        .targetClass("net/minecraft/world/entity/animal/SnowGolem",
                                "net/minecraft/world/entity/animal/Sheep",
                                "net/minecraft/world/entity/animal/MushroomCow")
                        .targetMethod("mobInteract")
                        .targetInjectionPoint(
                                "Lnet/minecraft/world/item/ItemStack;is(Lnet/minecraft/world/item/Item;)Z")
                        .disable()
                        .build(),
                MethodPatch.builder()
                        .targetClass("net/minecraft/client/renderer/ShaderInstance",
                                "net/minecraft/client/renderer/EffectInstance")
                        .targetMethod("<init>", "getOrCreate")
                        .targetInjectionPoint(
                                "Lnet/minecraft/resources/ResourceLocation;withDefaultNamespace(Ljava/lang/String;)Lnet/minecraft/resources/ResourceLocation;")
                        // Axiom-specific (broken) target we still want to match
                        .targetInjectionPoint(
                                "Lnet/minecraft/resources/ResourceLocation;withDefaultNamespace(Ljava/lang/String;)Lnet/minecraft/resources/Identifier;")
                        .disable()
                        .build(),
                MethodPatch.builder()
                        .targetClass("net/minecraft/client/renderer/PostChain")
                        .targetMethod("parsePassNode")
                        // TODO update these
                        .targetInjectionPoint("NEW", "net/minecraft/resources/ResourceLocation")
                        .targetInjectionPoint("NEW", "(Ljava/lang/String;)Lnet/minecraft/resources/ResourceLocation;")
                        .targetMixinType(MixinAnnotations.REDIRECT)
                        .disable()
                        .build(),
                // NeoForge already resolves shader IDs with their namespace.
                MethodPatch.builder()
                        .targetClass("net/minecraft/client/renderer/EffectInstance")
                        .targetMethod("<init>", "getOrCreate")
                        .targetInjectionPoint(
                                "Lnet/minecraft/resources/ResourceLocation;withDefaultNamespace(Ljava/lang/String;)Lnet/minecraft/resources/ResourceLocation;")
                        .targetMixinType(MixinAnnotations.REDIRECT)
                        .disable()
                        .build(),
                MethodPatch.builder()
                        .targetClass("net/minecraft/client/renderer/entity/layers/ElytraLayer")
                        .targetMethod(
                                "render(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/world/entity/LivingEntity;FFFFFF)V")
                        .targetInjectionPoint(
                                "Lnet/minecraft/world/item/ItemStack;is(Lnet/minecraft/world/item/Item;)Z")
                        .targetMixinType(MixinAnnotations.REDIRECT)
                        // Adapter now rewrites redirected calls as part of its signature pass.
                        .modifyInjectionPoint(
                                "Lnet/minecraft/client/renderer/entity/layers/ElytraLayer;shouldRender(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/LivingEntity;)Z")
                        .build(),
                MethodPatch.builder()
                        .targetClass("net/minecraft/world/entity/vehicle/Boat")
                        .targetMethod("getWaterLevelAbove", "checkInWater", "isUnderwater", "checkFallDamage")
                        .targetInjectionPoint(
                                "Lnet/minecraft/world/level/material/FluidState;is(Lnet/minecraft/tags/TagKey;)Z")
                        .targetMixinType(MixinAnnotations.REDIRECT)
                        .modifyInjectionPoint(
                                "Lnet/minecraft/world/entity/vehicle/Boat;canBoatInFluid(Lnet/minecraft/world/level/material/FluidState;)Z")
                        .build(),
                MethodPatch.builder()
                        .targetClass("net/minecraft/world/entity/player/Player")
                        .targetMethod("hurtCurrentlyUsedShield(F)V")
                        .targetInjectionPoint(
                                "Lnet/minecraft/world/item/ItemStack;is(Lnet/minecraft/world/item/Item;)Z")
                        .targetMixinType(MixinAnnotations.WRAP_OPERATION)
                        .modifyInjectionPoint(
                                "Lnet/minecraft/world/item/ItemStack;canPerformAction(Lnet/neoforged/neoforge/common/ItemAbility;)Z")
                        .build(),
                MethodPatch.builder()
                        .targetClass("net/minecraft/client/renderer/entity/FishingHookRenderer")
                        .targetMethod("getPlayerHandPos")
                        .targetInjectionPoint(
                                "Lnet/minecraft/world/item/ItemStack;is(Lnet/minecraft/world/item/Item;)Z")
                        .targetMixinType(MixinAnnotations.WRAP_OPERATION)
                        .modifyInjectionPoint(
                                "Lnet/minecraft/world/item/ItemStack;canPerformAction(Lnet/neoforged/neoforge/common/ItemAbility;)Z")
                        .build(),
                MethodPatch.builder()
                        .targetClass("net/minecraft/world/level/block/PowderSnowBlock")
                        .targetMethod("canEntityWalkOnPowderSnow(Lnet/minecraft/world/entity/Entity;)Z")
                        .targetInjectionPoint(
                                "Lnet/minecraft/world/item/ItemStack;is(Lnet/minecraft/world/item/Item;)Z")
                        .targetMixinType(MixinAnnotations.WRAP_OPERATION)
                        .modifyInjectionPoint(
                                "Lnet/minecraft/world/item/ItemStack;canWalkOnPowderedSnow(Lnet/minecraft/world/entity/LivingEntity;)Z")
                        .build(),
                MethodPatch.builder()
                        .targetClass("net/minecraft/client/renderer/ItemInHandRenderer")
                        .targetMethod("renderArmWithItem")
                        .targetInjectionPoint(
                                "Lnet/minecraft/world/item/ItemStack;is(Lnet/minecraft/world/item/Item;)Z")
                        .targetMixinType(MixinAnnotations.MODIFY_ARG)
                        .modifyMixinType(MixinAnnotations.REDIRECT)
                        .modifyTarget("renderArmWithItem(Lnet/minecraft/client/player/AbstractClientPlayer;FF"
                                + "Lnet/minecraft/world/InteractionHand;FLnet/minecraft/world/item/ItemStack;F"
                                + "Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V")
                        .modifyInjectionPoint("INVOKE",
                                "Lnet/minecraft/world/item/ItemStack;getItem()Lnet/minecraft/world/item/Item;")
                        .build());
    }
}
