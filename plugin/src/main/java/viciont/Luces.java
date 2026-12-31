package viciont;

import com.crissyjuanxd.vicionteffects.api.EfectoVivo;
import com.crissyjuanxd.vicionteffects.api.ViciontEffectsAPI;
import org.bukkit.Location;
import org.bukkit.plugin.Plugin;

/** El efecto de ViciontEffects alrededor de un parlante. Solo se usa si ese plugin está puesto. */
final class Luces {
  private final EfectoVivo vivo;

  private Luces(EfectoVivo vivo) {
    this.vivo = vivo;
  }

  /** Guarda la disco en ViciontEffects la primera vez; desde ahí se cambia con su editor. */
  static boolean preparar(Plugin plugin, String efecto) {
    if (efecto.equals("conciertos/disco"))
      ViciontEffectsAPI.registrar(plugin, efecto, "luces.json");
    return ViciontEffectsAPI.existe(efecto);
  }

  static Luces encender(String efecto, Location sitio) {
    EfectoVivo vivo = ViciontEffectsAPI.lanza(efecto).en(sitio).sinGolpes().ya();
    return vivo == null ? null : new Luces(vivo);
  }

  /** Falso si alguien las quitó desde ViciontEffects. */
  boolean encendidas() {
    return vivo.vive();
  }

  void apagar() {
    if (vivo.vive()) vivo.parar();
  }
}
