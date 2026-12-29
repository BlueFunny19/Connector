package org.sinytra.connector.transformer.transform;

import java.util.List;

import org.sinytra.adapter.api.MethodPatch;

public class MixinPatches {
    public static List<MethodPatch> getPriorityPatches() {
        return List.of(
                MethodPatch.builder()
                        .targetClass("net/minecraft/world/item/ItemStack")
                        .targetMethod("useOn")
                        .targetInjectionPoint("INVOKE",
                                "Lnet/minecraft/world/item/ItemStack;getItem()Lnet/minecraft/world/item/Item;")
                        // The method is added by Connector at runtime; Adapter cannot infer its parameters.
                        .modifyTarget("connector_useOn(Lnet/minecraft/world/item/context/UseOnContext;)"
                                + "Lnet/minecraft/world/InteractionResult;")
                        .replaceInjectionPoint("RETURN", null)
                        .build(),
                MethodPatch.builder()
                        .targetClass("net/minecraft/world/entity/monster/piglin/PiglinAi")
                        .targetMethod("isBarterCurrency(Lnet/minecraft/world/item/ItemStack;)Z")
                        .targetInjectionPoint("INVOKE", "Lnet/minecraft/world/item/ItemStack;is(Ljava/lang/Object;)Z")
                        .modifyTarget("connector$isBarterCurrency(Lnet/minecraft/world/item/ItemStack;)Z")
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
                        .build());
    }

    public static List<MethodPatch> getPatches() {
        return List.of(
                // NeoForge moves shearing to IShearable with no viable replacement, so we disable it for now
                MethodPatch.builder()
                        .targetClass("net/minecraft/world/entity/animal/golem/SnowGolem",
                                "net/minecraft/world/entity/animal/sheep/Sheep")
                        .targetMethod("mobInteract")
                        .targetInjectionPoint("Lnet/minecraft/world/item/ItemStack;is(Ljava/lang/Object;)Z")
                        .disable()
                        .build());

    }
}
