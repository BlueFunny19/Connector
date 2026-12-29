package org.sinytra.connector.mod.mixin.item;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

import net.minecraft.world.entity.monster.piglin.PiglinAi;
import net.minecraft.world.item.ItemStack;

@Mixin(PiglinAi.class)
public interface PiglinBarterInvoker {
    @Invoker(value = "connector$isBarterCurrency", remap = false)
    static boolean connector$invokeVanillaPredicate(ItemStack stack) {
        throw new AssertionError();
    }
}
