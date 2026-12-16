package viciont.mixin;

import java.util.Arrays;
import net.minecraft.client.gui.screen.option.SoundOptionsScreen;
import net.minecraft.client.option.SimpleOption;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import viciont.Settings;

/** Añade la barra «Viciont Parlante» junto a las demás categorías de sonido. */
@Mixin(SoundOptionsScreen.class)
abstract class SoundOptionsScreenMixin {
  @Inject(method = "getVolumeOptions", at = @At("RETURN"), cancellable = true)
  private void viciontparlante$addVolume(CallbackInfoReturnable<SimpleOption<?>[]> cir) {
    SimpleOption<?>[] options = cir.getReturnValue();
    SimpleOption<?>[] extended = Arrays.copyOf(options, options.length + 1);
    extended[options.length] = Settings.VOLUME;
    cir.setReturnValue(extended);
  }
}
