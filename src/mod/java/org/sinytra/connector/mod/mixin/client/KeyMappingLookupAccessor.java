package org.sinytra.connector.mod.mixin.client;

import java.util.Collection;
import java.util.EnumMap;
import java.util.Map;

import com.mojang.blaze3d.platform.InputConstants;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.KeyMapping;

import net.neoforged.neoforge.client.settings.KeyMappingLookup;
import net.neoforged.neoforge.client.settings.KeyModifier;

@Mixin(KeyMappingLookup.class)
public interface KeyMappingLookupAccessor {
    @Accessor("map")
    EnumMap<KeyModifier, Map<InputConstants.Key, Collection<KeyMapping>>> connector$getMappings();
}
