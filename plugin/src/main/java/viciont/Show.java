package viciont;

import java.util.Collection;
import java.util.List;
import java.util.function.Supplier;
import org.bukkit.entity.Player;

/** La canción de un efecto. No sale de ningún parlante: la oyen todos los que lo ven, igual de fuerte. */
final class Show {
  private static final int FADE = 25;
  final Music.Stream stream;
  final double from;
  private final double volume;
  private final Supplier<? extends Collection<? extends Player>> audience;
  private Collection<? extends Player> last = List.of();
  private int frames, quiet, left = -1;
  private boolean started;
  // Los pone el hilo que la carga
  volatile boolean ready;
  volatile String failure;

  Show(
      Music.Stream stream,
      double from,
      double volume,
      Supplier<? extends Collection<? extends Player>> audience) {
    this.stream = stream;
    this.from = from;
    this.volume = Math.clamp(volume, 0, 2);
    this.audience = audience;
  }

  void start() {
    started = true;
  }

  boolean sounding() {
    return started && quiet == 0 && frames > 0;
  }

  double second() {
    return from + frames / 20.0;
  }

  // Los que la estaban oyendo, aunque el efecto ya se les haya quitado, oyen cómo se apaga.
  void stop(boolean now) {
    if (left >= 0) return;
    if (!now && started) last = List.copyOf(audience.get());
    left = now || !started ? 0 : FADE;
  }

  boolean over() {
    return left == 0 || failure != null;
  }

  Collection<? extends Player> listeners() {
    return left >= 0 ? last : audience.get();
  }

  double gain() {
    return left < 0 ? volume : volume * left / FADE;
  }

  byte[] sample() {
    if (!started) return null;
    if (left > 0) left--;
    byte[] pcm;
    try {
      pcm = stream.poll();
    } catch (PlaybackError e) {
      failure = e.status;
      return null;
    }
    if (pcm != null) {
      frames++;
      quiet = 0;
    } else if (++quiet > 600 && !stream.ended()) failure = "internet dejó de mandar audio";
    return pcm;
  }
}
