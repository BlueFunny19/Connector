package org.sinytra.connectortest.mixin;

import org.spongepowered.asm.mixin.Mixin;

import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SnowballItem;

@Mixin(SnowballItem.class)
abstract class PiglinCurrencyItemMixin extends Item {
    protected PiglinCurrencyItemMixin(Properties properties) {
        super(properties);
    }

    @Override
    public boolean isPiglinCurrency(ItemStack stack) {
        return stack.getCount() == 2;
    }
}
