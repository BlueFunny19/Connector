package org.sinytra.connectortest.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.FlowerPotBlock;

@Mixin(FlowerPotBlock.class)
public interface FlowerPotAccessor {
    @Accessor(value = "field_11101", remap = false)
    Block connector$getPlant();

    @Accessor
    Block getPotted();
}
