package org.sinytra.connector.mod.mixin;

import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import net.minecraft.world.attribute.EnvironmentAttributeMap;

import net.neoforged.neoforge.common.world.ModifiableBiomeInfo;
import net.neoforged.neoforge.common.world.ModifiableBiomeInfo.BiomeInfo;

@Mixin(value = ModifiableBiomeInfo.class, remap = false)
public abstract class ModifiableBiomeInfoMixin {
    @Shadow
    @Final
    @Mutable
    private BiomeInfo originalBiomeInfo;

    @Shadow
    private @Nullable BiomeInfo modifiedBiomeInfo;

    @Unique
    public void connector$setAttributes(EnvironmentAttributeMap attributes) {
        var modified = this.modifiedBiomeInfo;
        var current = modified == null ? this.originalBiomeInfo : modified;
        if (current.attributes() == attributes) {
            return;
        }
        var updated = new BiomeInfo(current.climateSettings(), attributes, current.effects(),
                current.generationSettings());
        // Keep native modifiers eligible until they initialize their own snapshot.
        if (modified == null) {
            this.originalBiomeInfo = updated;
        } else {
            this.modifiedBiomeInfo = updated;
        }
    }
}
