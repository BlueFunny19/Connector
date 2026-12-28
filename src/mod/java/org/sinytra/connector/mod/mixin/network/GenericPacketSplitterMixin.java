package org.sinytra.connector.mod.mixin.network;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;

import net.neoforged.neoforge.network.filters.GenericPacketSplitter;

import org.sinytra.connector.mod.compat.PacketSplitTrial;

@Mixin(GenericPacketSplitter.class)
public abstract class GenericPacketSplitterMixin {
    @WrapOperation(
            method = "encode(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;Ljava/util/List;)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/network/codec/StreamCodec;encode(Ljava/lang/Object;Ljava/lang/Object;)V"))
    private void measurePayload(StreamCodec<?, ?> codec, Object buffer, Object packet, Operation<Void> original) {
        if (packet instanceof ClientboundCustomPayloadPacket || packet instanceof ServerboundCustomPayloadPacket) {
            // The splitter may pass the original packet on to PacketEncoder after measuring it.
            try (var ignored = new PacketSplitTrial()) {
                original.call(codec, buffer, packet);
            }
        } else {
            original.call(codec, buffer, packet);
        }
    }
}
