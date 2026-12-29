package org.sinytra.connector.mod.mixin.client;

import java.util.Collection;
import java.util.Map;

import com.mojang.blaze3d.platform.InputConstants;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import net.minecraft.client.KeyMapping;

import net.neoforged.neoforge.client.settings.KeyMappingLookup;
import net.neoforged.neoforge.client.settings.KeyModifier;

@Mixin(KeyMapping.class)
public abstract class KeyMappingMixin {
    @Final
    @Shadow
    private static KeyMappingLookup MAP;

    @Shadow(aliases = "MAP")
    private static final Map<InputConstants.Key, Collection<KeyMapping>> vanillaKeyMapping;

    static {
        // Vanilla's field exposes lists; NeoForge stores them by modifier.
        vanillaKeyMapping = ((KeyMappingLookupAccessor) MAP).connector$getMappings().get(KeyModifier.NONE);
    }
}
