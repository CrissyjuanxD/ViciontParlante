package viciont;

import com.crissyjuanxd.vicionteffects.api.Radio;
import com.crissyjuanxd.vicionteffects.api.ViciontEffectsAPI;
import java.util.Collection;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.bukkit.entity.Player;

/** Pone las canciones de los efectos de ViciontEffects que llevan un enlace. */
final class RadioEfectos implements Radio {
  private final Parlante parlante;

  private RadioEfectos(Parlante parlante) {
    this.parlante = parlante;
  }

  static void conectar(Parlante parlante) {
    ViciontEffectsAPI.radio(new RadioEfectos(parlante));
  }

  static void quitar() {
    ViciontEffectsAPI.radio(null);
  }

  @Override
  public boolean sirve(String enlace) {
    return Music.single(enlace) != null;
  }

  @Override
  public void mira(String enlace, Consumer<Tema> bien, Consumer<String> mal) {
    parlante.look(
        enlace,
        t -> {
          String title = t.title(), artist = t.artist();
          // En YouTube el título casi siempre trae ya el artista
          boolean has = title.toLowerCase().contains(artist.toLowerCase());
          bien.accept(new Tema(has ? title : title + " - " + artist, t.seconds()));
        },
        mal);
  }

  @Override
  public Emision prepara(
      String enlace,
      double segundo,
      double volumen,
      Supplier<? extends Collection<? extends Player>> quienes) {
    Show show = parlante.show(enlace, segundo, volumen, quienes);
    return new Emision() {
      @Override
      public boolean lista() {
        return show.ready;
      }

      @Override
      public String fallo() {
        return show.failure;
      }

      @Override
      public void empieza() {
        show.start();
      }

      @Override
      public boolean suena() {
        return show.sounding();
      }

      @Override
      public double segundo() {
        return show.second();
      }

      @Override
      public void para(boolean deGolpe) {
        show.stop(deGolpe);
      }
    };
  }
}
