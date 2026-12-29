package org.sinytra.connectortest.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.world.entity.monster.piglin.PiglinAi;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

@Mixin(PiglinAi.class)
abstract class NativePiglinBarterMixin {
    @Inject(
            method = "isBarterCurrency",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/item/ItemStack;isPiglinCurrency()Z"),
            remap = false,
            cancellable = true,
            require = 1)
    private static void rejectCobblestone(ItemStack stack, CallbackInfoReturnable<Boolean> callback) {
        if (stack.is(Items.COBBLESTONE)) {
            callback.setReturnValue(false);
        }
    }
}
