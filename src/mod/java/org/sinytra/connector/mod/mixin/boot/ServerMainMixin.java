package org.sinytra.connector.mod.mixin.boot;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.server.Main;

import org.sinytra.connector.mod.ConnectorLoader;

@Mixin(Main.class)
public abstract class ServerMainMixin {
    @Inject(
            method = "main",
            at = @At(value = "INVOKE", target = "Lnet/neoforged/neoforge/server/loading/ServerModLoader;load()V"))
    private static void earlyInit(CallbackInfo ci) {
        ConnectorLoader.load();
    }
}
