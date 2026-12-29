package org.sinytra.connector.mod.mixin.registries;

import java.lang.invoke.MethodHandles;
import java.util.List;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.resources.RegistryDataLoader;

import net.neoforged.neoforge.registries.DataPackRegistriesHooks;

import org.sinytra.connector.mod.ConnectorMod;

@Mixin(RegistryDataLoader.class)
public abstract class RegistryDataLoaderMixin {
    @Final
    @Mutable
    @Shadow
    public static List<RegistryDataLoader.RegistryData<?>> WORLD_REGISTRIES;

    @ModifyExpressionValue(
            method = "<clinit>",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/neoforged/neoforge/registries/DataPackRegistriesHooks;captureWorldRegistries(Ljava/util/List;)Ljava/util/List;"))
    private static List<RegistryDataLoader.RegistryData<?>> captureWorldRegistryView(
            List<RegistryDataLoader.RegistryData<?>> view,
            @Share("worldRegistryView") LocalRef<List<RegistryDataLoader.RegistryData<?>>> capturedView) {
        capturedView.set(view);
        return view;
    }

    // Mods such as WorldWeaver replace the world registry list at the end of static initialization.
    // https://github.com/quiqueck/WorldWeaver/blob/8861dbf39c85cdafbaf2caab1783d11c26d78f44/wover-core-api/src/main/java/org/betterx/wover/core/mixin/registry/RegistryDataLoaderMixin.java#L28
    @Inject(method = "<clinit>", at = @At("TAIL"), order = 1100)
    private static void reconcileWorldRegistries(
            CallbackInfo ci,
            @Share("worldRegistryView") LocalRef<List<RegistryDataLoader.RegistryData<?>>> capturedView) {
        var view = capturedView.get();
        if (WORLD_REGISTRIES == view) {
            return;
        }

        ConnectorMod.LOGGER.info("Detected changes in WORLD_REGISTRIES, updating NeoForge references");
        var replacement = List.copyOf(WORLD_REGISTRIES);
        var group = connector$getWorldRegistryGroup();
        var registryData = group.connector$getRegistryData();
        var registryKeys = group.connector$getRegistryKeys();
        registryData.clear();
        registryData.addAll(replacement);
        registryKeys.clear();
        for (var data : replacement) {
            registryKeys.add(data.key());
        }

        // Keep world loading and NeoForge registrations on the same backing list.
        WORLD_REGISTRIES = view;
    }

    @Unique
    private static DatapackRegistryGroupAccessor connector$getWorldRegistryGroup() {
        // A static Mixin accessor would have to name NeoForge's private nested type in its return descriptor.
        Class<?> hooks = DataPackRegistriesHooks.class;
        try {
            var lookup = MethodHandles.privateLookupIn(hooks, MethodHandles.lookup());
            var groupType = lookup.findClass(hooks.getName() + "$DatapackRegistryGroup");
            return (DatapackRegistryGroupAccessor) lookup.findStaticVarHandle(hooks, "WORLD_REGISTRIES", groupType)
                    .get();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Could not access NeoForge's world registry group", e);
        }
    }
}
