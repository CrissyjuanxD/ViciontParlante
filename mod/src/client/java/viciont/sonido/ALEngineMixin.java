package viciont.sonido;

import java.nio.ByteBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.watermedia.api.player.ALEngine;
import viciont.Effects;

/**
 * WaterMedia no enseña el sonido que reproduce: aquí se mira cada trozo justo después de que lo
 * manda a OpenAL, para que las luces de ViciontEffects sigan la música. No cambia nada y va en su
 * propia configuración, que es opcional: si otra versión de WaterMedia es distinta, solo se quedan
 * las luces con un ritmo cualquiera.
 */
@Mixin(value = ALEngine.class, remap = false)
abstract class ALEngineMixin {
  @Shadow
  abstract long pendingMs();

  @Inject(method = "push", at = @At("RETURN"))
  private void viciontparlante$heard(ByteBuffer data, CallbackInfoReturnable<Boolean> ci) {
    ALEngine engine = (ALEngine) (Object) this;
    if (ci.getReturnValueZ() && Effects.follows(engine)) Effects.heard(engine, data, pendingMs());
  }
}
