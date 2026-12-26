package org.sinytra.connectortest.mixin;

import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.client.Minecraft;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;

@Mixin(ItemStack.class)
abstract class ItemStackMixin {
    // This must disappear before the dedicated server resolves references in this common mixin.
    @Unique
    @Environment(EnvType.CLIENT)
    private static boolean connector$clientLevel() {
        return Minecraft.getInstance().level != null;
    }

    // In a Fabric jar, useOn calls getItem directly. NeoForge moves that call to a lambda.
    @Inject(
            method = "method_7981(Lnet/minecraft/class_1838;)Lnet/minecraft/class_1269;",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/class_1799;method_7909()Lnet/minecraft/class_1792;"),
            remap = false,
            cancellable = true)
    private void useStick(UseOnContext context, CallbackInfoReturnable<InteractionResult> callback) {
        if (context.getItemInHand().is(Items.STICK)) {
            callback.setReturnValue(InteractionResult.CONSUME);
        }
    }
}
