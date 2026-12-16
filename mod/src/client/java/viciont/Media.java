package viciont;

import java.io.IOException;
import java.net.URI;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import org.watermedia.api.player.ALEngine;
import org.watermedia.api.player.MRL;
import org.watermedia.api.player.MediaPlayer;
import org.watermedia.api.player.PlayerAPI;

/**
 * Todo el audio pasa por WaterMedia: él resuelve los enlaces (yt-dlp y po_token para YouTube) y los
 * reproduce con FFmpeg por OpenAL. Este mod no lleva decodificadores ni ejecuta programas.
 */
final class Media {
  private Media() {}

  /** Enlace ya resuelto por WaterMedia (lo guarda en caché unas horas). Bloquea hasta que termina. */
  static MRL resolve(URI uri, long timeoutMs) throws Exception {
    return resolve(uri, timeoutMs, false, () -> false);
  }

  /**
   * Igual, pero {@code fresh} pide a WaterMedia enlaces nuevos (los de YouTube caducan o dejan de
   * responder) y {@code cancelled} corta la espera en cuanto la canción ya no hace falta.
   */
  static MRL resolve(URI uri, long timeoutMs, boolean fresh, java.util.function.BooleanSupplier cancelled)
      throws Exception {
    MRL mrl = PlayerAPI.mrl(uri);
    if (fresh || mrl.status().regenerable()) mrl = mrl.reload();
    long until = System.nanoTime() + timeoutMs * 1_000_000L;
    while (!mrl.await(250)) {
      if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted())
        throw new InterruptedException();
      if (System.nanoTime() > until) throw new TimeoutException("WaterMedia tardó demasiado");
    }
    if (!mrl.status().loaded() || mrl.sourceCount() == 0) {
      Throwable cause = mrl.exception();
      if (cause instanceof Exception e) throw e;
      throw new IOException("Vídeo no disponible", cause);
    }
    return mrl;
  }

  /** Empieza a resolver un enlace en segundo plano, para que la siguiente canción entre al momento. */
  static void preload(URI uri) {
    PlayerAPI.mrl(uri);
  }

  /** Reproductor solo de audio (sin vídeo) para la primera fuente del enlace. Hilo del cliente. */
  static MediaPlayer player(MRL mrl) throws IOException {
    return player(mrl, engine -> {});
  }

  /** Igual, y entrega el motor de OpenAL para poder comprobar que de verdad está sonando. */
  static MediaPlayer player(MRL mrl, Consumer<ALEngine> engine) throws IOException {
    MediaPlayer player =
        PlayerAPI.player(
            mrl,
            () -> null,
            () -> {
              ALEngine created = PlayerAPI.alEngine();
              engine.accept(created);
              return created;
            });
    if (player == null) throw new IOException("WaterMedia no pudo abrir el audio");
    return player;
  }

  /** Duración de un archivo de audio en segundos, abriéndolo en silencio. 0 si no se sabe. */
  static int probe(MRL mrl) throws Exception {
    var source = mrl.source(0);
    if (source != null && source.metadata() != null && source.metadata().durationMs() > 0)
      return (int) Math.min(source.metadata().durationMs() / 1000, 36000);
    MediaPlayer player = player(mrl);
    try {
      player.volume(0);
      player.startPaused();
      long until = System.nanoTime() + 15_000_000_000L;
      while (System.nanoTime() < until) {
        if (player.error()) {
          Throwable cause = player.exception();
          throw new IOException("No es un archivo de audio compatible", cause);
        }
        long duration = player.duration();
        if (duration > 0) return player.live() ? 0 : (int) Math.min(duration / 1000, 36000);
        Thread.sleep(50);
      }
      throw new TimeoutException("WaterMedia tardó demasiado");
    } finally {
      player.release();
    }
  }
}
