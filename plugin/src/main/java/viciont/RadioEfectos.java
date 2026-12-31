package viciont;

import com.crissyjuanxd.vicionteffects.api.Radio;
import com.crissyjuanxd.vicionteffects.api.ViciontEffectsAPI;
import java.util.Collection;
import java.util.function.Supplier;
import org.bukkit.entity.Player;

/** Pone las canciones de los efectos de ViciontEffects que llevan un enlace. */
final class RadioEfectos implements Radio {
  private final Parlante parlante;

  private RadioEfectos(Parlante parlante) {
    this.parlante = parlante;
  }

  /** Falso si el ViciontEffects del servidor es anterior a la 1.2.0, que lo pedía de otra forma. */
  static boolean conectar(Parlante parlante) {
    try {
      Radio.class.getMethod("prepara", Tema.class, double.class, double.class, Supplier.class);
    } catch (NoSuchMethodException e) {
      return false;
    }
    ViciontEffectsAPI.radio(new RadioEfectos(parlante));
    return true;
  }

  static void quitar() {
    ViciontEffectsAPI.radio(null);
  }

  @Override
  public boolean sirve(String enlace) {
    return Track.single(enlace, "", 0) != null;
  }

  @Override
  public Emision prepara(
      Tema tema,
      double segundo,
      double volumen,
      Supplier<? extends Collection<? extends Player>> quienes) {
    Track track = Track.single(tema.enlace(), tema.titulo(), tema.segundos());
    Show show = new Show(track, tema.enlace().strip(), segundo, volumen, quienes);
    parlante.add(show);
    return new Emision() {
      @Override
      public boolean lista() {
        return show.isReady();
      }

      @Override
      public String fallo() {
        return show.failure;
      }

      @Override
      public void empieza(double segundo) {
        show.start(segundo);
      }

      @Override
      public boolean suena() {
        return show.sounding();
      }

      @Override
      public double segundo() {
        return show.position(System.currentTimeMillis()) / 1000.0;
      }

      @Override
      public void para(boolean deGolpe) {
        show.stop(deGolpe);
        parlante.remove(show);
      }
    };
  }
}
