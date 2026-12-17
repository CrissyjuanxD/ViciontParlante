package viciont.mixin;

import net.minecraft.client.sound.SoundEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import viciont.ParlanteClient;

/**
 * Justo antes de que Minecraft destruya su OpenAL (F3+T, cambio de auriculares o al salir), con él
 * todavía activo, se suelta el audio de los parlantes. Así WaterMedia libera sus fuentes sin error y
 * nada queda atado a un sonido que ya no existe.
 */
@Mixin(SoundEngine.class)
abstract class SoundEngineMixin {
  @Inject(method = "close", at = @At("HEAD"))
  private void viciontparlante$beforeClose(CallbackInfo ci) {
    ParlanteClient.soundStopping();
  }
}
