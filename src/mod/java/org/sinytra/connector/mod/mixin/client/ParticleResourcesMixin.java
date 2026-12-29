package org.sinytra.connector.mod.mixin.client;

import java.util.Map;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.particle.ParticleProvider;
import net.minecraft.client.particle.ParticleResources;
import net.minecraft.resources.Identifier;

import org.sinytra.connector.mod.compat.ParticleProviderMap;

@Mixin(ParticleResources.class)
public abstract class ParticleResourcesMixin {
    @Shadow
    @Final
    private Map<Identifier, ParticleProvider<?>> providers;

    // Added by ConnectorClassProcessor with the vanilla descriptor.
    @Shadow(aliases = "providers", remap = false)
    private Int2ObjectMap<ParticleProvider<?>> connector$providers;

    // The unpatched game exposes the same method name with a different JVM return descriptor.
    public Int2ObjectMap<ParticleProvider<?>> getProviders() {
        return this.connector$providers;
    }

    @Inject(
            method = "<init>()V",
            at = @At(
                    value = "FIELD",
                    target = "Lnet/minecraft/client/particle/ParticleResources;providers:Ljava/util/Map;",
                    opcode = Opcodes.PUTFIELD,
                    shift = At.Shift.AFTER,
                    unsafe = true),
            require = 1)
    private void connector$initProviders(CallbackInfo ci) {
        this.connector$providers = new ParticleProviderMap(this.providers);
    }
}
