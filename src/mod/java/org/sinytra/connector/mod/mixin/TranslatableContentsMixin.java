package org.sinytra.connector.mod.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import net.minecraft.network.chat.contents.TranslatableContents;

@Mixin(TranslatableContents.class)
public class TranslatableContentsMixin {
    // NeoForge validates arguments in development only. Fabric mods may use null or objects
    // that format through toString(). Leave the separate serialization check intact.
    @ModifyExpressionValue(
            method = "<init>",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/network/chat/contents/TranslatableContents;isAllowedPrimitiveArgument(Ljava/lang/Object;)Z"))
    private static boolean connector$allowDisplayArgument(boolean original) {
        return true;
    }
}
