package org.sinytra.connector.mod.mixin.network;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.network.RegistryFriendlyByteBuf;

import org.sinytra.connector.mod.compat.PacketSplitTrial;

@Mixin(targets = "net.minecraft.network.codec.StreamCodec$1")
public abstract class StreamCodecMixin {
    @Inject(method = "encode(Ljava/lang/Object;Ljava/lang/Object;)V", at = @At("HEAD"))
    private void trackPayload(Object buffer, Object value, CallbackInfo ci) {
        if (value instanceof RegistryFriendlyByteBuf payload) {
            PacketSplitTrial.track(payload);
        }
    }
}
