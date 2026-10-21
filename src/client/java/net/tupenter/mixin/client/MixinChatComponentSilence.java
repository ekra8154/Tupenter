package net.tupenter.mixin.client;

import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.network.chat.Component;
import net.tupenter.TupenterModClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * #silent for client-side commands. A server command's reply comes back as a
 * packet, which MixinClientPacketListener holds back. A client command (another
 * mod's, like /infinitedance, or Tupenter's own) never asks the server: it
 * prints straight into chat, right while the #silent statement is being sent.
 * This catches that. Errors still show, and so does /echo, whose whole job is
 * to print (see TupenterModClient.silencesClientMessage).
 */
@Mixin(ChatComponent.class)
public abstract class MixinChatComponentSilence {

    @Inject(method = "addMessage(Lnet/minecraft/network/chat/Component;)V", at = @At("HEAD"), cancellable = true)
    private void tupenter$silenceClientCommand(Component message, CallbackInfo ci) {
        if (TupenterModClient.silencesClientMessage(message)) {
            ci.cancel();
        }
    }
}
