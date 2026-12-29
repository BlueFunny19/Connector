package org.sinytra.connectortest.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.world.entity.monster.piglin.PiglinAi;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

@Mixin(PiglinAi.class)
abstract class PiglinBarterMixin {
    @ModifyArg(
            method = "canAdmire",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/entity/monster/piglin/PiglinAi;isBarterCurrency(Lnet/minecraft/world/item/ItemStack;)Z"),
            index = 0,
            remap = false,
            require = 1)
    private static ItemStack checkStickAsGold(ItemStack stack) {
        return stack.is(Items.STICK) ? new ItemStack(Items.GOLD_INGOT) : stack;
    }

    @Inject(
            method = "isBarterCurrency",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/item/ItemStack;is(Ljava/lang/Object;)Z"),
            remap = false,
            cancellable = true,
            require = 1)
    private static void addFabricCurrency(ItemStack stack, CallbackInfoReturnable<Boolean> callback) {
        if (stack.is(Items.COPPER_INGOT) || stack.is(Items.COBBLESTONE)
                || (stack.is(Items.SNOWBALL) && stack.getCount() == 1)) {
            callback.setReturnValue(true);
        }
    }
}
