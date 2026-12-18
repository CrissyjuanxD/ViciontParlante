package viciont;

import java.io.IOException;
import java.net.URI;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import net.minecraft.client.MinecraftClient;
import org.lwjgl.openal.ALC;
import org.lwjgl.openal.ALC10;
import org.lwjgl.openal.EXTThreadLocalContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.watermedia.api.player.ALEngine;
import org.watermedia.api.player.MRL;
import org.watermedia.api.player.MediaPlayer;
import org.watermedia.api.player.PlayerAPI;
import org.watermedia.api.util.MediaQuality;

/**
 * Todo el audio pasa por WaterMedia: él resuelve los enlaces (yt-dlp y po_token para YouTube) y los
 * reproduce con FFmpeg por OpenAL. Este mod no lleva decodificadores ni ejecuta programas.
 */
final class Media {
  private static final Logger LOG = LoggerFactory.getLogger("ViciontParlante");

  private Media() {}

  /**
   * Contexto de OpenAL activo, el mismo que mira WaterMedia al crear y usar su motor de audio. Cambia
   * cuando Minecraft reinicia su sonido (F3+T, otros auriculares) y es 0 si el juego no tiene sonido.
   */
  static long context() {
    long local = 0;
    try {
      if (ALC.getCapabilities().ALC_EXT_thread_local_context)
        local = EXTThreadLocalContext.alcGetThreadContext();
    } catch (RuntimeException | LinkageError ignored) {
    }
    try {
      return local != 0 ? local : ALC10.alcGetCurrentContext();
    } catch (RuntimeException | LinkageError e) {
      return 0;
    }
  }

  /**
   * Suelta un reproductor sin que nunca pueda cerrar el juego. WaterMedia corta la descarga y libera
   * el decodificador y su memoria antes de tocar el sonido; lo único que puede fallar después es
   * soltar las fuentes de un OpenAL que Minecraft ya destruyó, y esas se fueron con él.
   */
  static void release(MediaPlayer player) {
    if (player == null) return;
    try {
      player.release();
    } catch (RuntimeException | LinkageError e) {
      LOG.debug("El audio ya estaba suelto: {}", e.toString());
    }
  }

  /**
   * Enlace ya resuelto por WaterMedia (lo guarda en caché unas horas). Bloquea hasta que termina:
   * solo para leer datos al añadir una canción, nunca para reproducir.
   */
  static MRL resolve(URI uri, long timeoutMs) throws Exception {
    MRL mrl = request(uri, false);
    if (!mrl.await(timeoutMs)) throw new TimeoutException("WaterMedia tardó demasiado");
    if (!mrl.status().loaded() || mrl.sourceCount() == 0) {
      Throwable cause = mrl.exception();
      if (cause instanceof Exception e) throw e;
      throw new IOException("Vídeo no disponible", cause);
    }
    return mrl;
  }

  private static boolean warmed;

  /**
   * La primera canción de cada sesión de juego paga que WaterMedia prepare yt-dlp (comprueba si hay
   * versión nueva y el sistema lo arranca en frío; en un PC modesto con Windows son unos 20 s). Se
   * hace una vez al entrar a un servidor con el parlante, unos segundos después para no estorbar la
   * carga del mundo, y solo si aún no se ha pedido ninguna canción.
   */
  static synchronized void warmUp() {
    if (warmed) return;
    warmed = true;
    try {
      CompletableFuture.delayedExecutor(10, TimeUnit.SECONDS, MinecraftClient.getInstance())
          .execute(
              () -> {
                if (!requested.isEmpty()) return;
                try {
                  PlayerAPI.mrl(URI.create("https://www.youtube.com/watch?v=jNQXAC9IVRw"));
                } catch (RuntimeException | LinkageError ignored) {
                }
              });
    } catch (RuntimeException | LinkageError ignored) {
    }
  }

  /** Enlaces que este mod ya ha pedido a WaterMedia (para no esperar antes de abrirlos). */
  private static final Set<URI> requested = ConcurrentHashMap.newKeySet();
  /** Enlaces cuyo audio en caché no sonó (YouTube lo rechazó): la próxima vez se piden de nuevo. */
  private static final Set<URI> stale = ConcurrentHashMap.newKeySet();

  /**
   * El enlace de WaterMedia para {@code uri}: el que ya tiene en caché o uno nuevo. Si el de la
   * caché falló, caducó o no llegó a sonar, se pide otra vez.
   */
  static MRL request(URI uri, boolean fresh) {
    MRL mrl = PlayerAPI.mrl(uri);
    boolean bad = stale.remove(uri);
    MRL.Status status = mrl.status();
    if (status != MRL.Status.FETCHING && (fresh || bad || status.regenerable())) mrl = mrl.reload();
    if (requested.size() > 300) requested.clear();
    requested.add(uri);
    return mrl;
  }

  /** Ya se pidió (o se está pidiendo): abrirlo no lanza otro yt-dlp. */
  static boolean requested(URI uri) {
    return requested.contains(uri);
  }

  /** El audio de este enlace no sonó: que la próxima vez no se use el de la caché. */
  static void stale(URI uri) {
    if (stale.size() > 300) stale.clear();
    stale.add(uri);
  }

  /** Empieza a resolver un enlace en segundo plano, para que la canción entre al momento. */
  static void preload(URI uri) {
    request(uri, false);
  }

  /** Reproductor solo de audio (sin vídeo) para la primera fuente del enlace. Hilo del cliente. */
  static MediaPlayer player(MRL mrl) throws IOException {
    return player(mrl, engine -> {});
  }

  /**
   * Igual, y entrega el motor de OpenAL para poder comprobar que de verdad está sonando.
   *
   * <p>Los vídeos de YouTube llegan con la imagen y el sonido por separado, y WaterMedia abre
   * siempre la imagen como entrada principal aunque no se dibuje. Por defecto elige la de 1440p:
   * pedir la más pequeña hace que abrir y adelantar sea más rápido y gaste mucha menos conexión.
   */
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
    player.quality(MediaQuality.LOWEST);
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
      release(player);
    }
  }
}
