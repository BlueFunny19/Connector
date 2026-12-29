package org.sinytra.connectortest.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.callback.LocalCapture;

import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

@Mixin(ItemStack.class)
abstract class ItemUseMixin {
    // Vanilla calls getItem here, but NeoForge dispatches server-side placement through CommonHooks.
    @Inject(
            method = "useOn",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/item/ItemStack;getItem()Lnet/minecraft/world/item/Item;"),
            remap = false,
            cancellable = true,
            locals = LocalCapture.CAPTURE_FAILHARD,
            require = 1)
    private void replacePlacement(UseOnContext context, CallbackInfoReturnable<InteractionResult> callback,
            Player player, BlockPos support, ItemStack stackBeforeUse) {
        var level = context.getLevel();
        var heldStack = context.getItemInHand();
        if (heldStack.is(Items.COBBLESTONE) && level.getBlockState(support).is(Blocks.POLISHED_ANDESITE)) {
            if (stackBeforeUse == heldStack || !ItemStack.matches(stackBeforeUse, heldStack)) {
                throw new AssertionError("The item-use hook did not capture an independent pre-use stack");
            }
            level.setBlock(support.relative(context.getClickedFace()), Blocks.REDSTONE_BLOCK.defaultBlockState(),
                    Block.UPDATE_ALL);
            callback.setReturnValue(InteractionResult.CONSUME);
        }
    }
}
