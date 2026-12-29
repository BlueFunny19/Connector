package org.sinytra.connector.mod.mixin.item;

import java.util.function.Function;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;

import org.sinytra.connector.mod.compat.ItemStackExtensions;

@Mixin(value = ItemStack.class, priority = 500)
public abstract class ItemStackMixin implements ItemStackExtensions {
    @ModifyArg(
            method = "useOn",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/item/ItemStack;onItemUse(Lnet/minecraft/world/item/context/UseOnContext;Ljava/util/function/Function;)Lnet/minecraft/world/InteractionResult;"))
    private Function<UseOnContext, InteractionResult> wrapUseOn(Function<UseOnContext, InteractionResult> original) {
        return context -> {
            InteractionResult result = this.connector_useOn(context);
            return result != null ? result : original.apply(context);
        };
    }

    // Match the locals at vanilla useOn's getItem invocation, including the snapshot in slot 4.
    @Unique
    @Override
    public InteractionResult connector_useOn(UseOnContext context) {
        Player player = context.getPlayer();
        BlockPos pos = context.getClickedPos();
        ItemStack stackBeforeUse = ((ItemStack) (Object) this).copy();
        return null;
    }
}
