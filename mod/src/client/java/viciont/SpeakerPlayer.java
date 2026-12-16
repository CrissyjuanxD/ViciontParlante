package viciont;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.openal.AL10;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.watermedia.api.player.ALEngine;
import org.watermedia.api.player.MRL;
import org.watermedia.api.player.MediaPlayer;

/**
 * Un parlante que este cliente oye. WaterMedia reproduce el audio y sigue el reloj del servidor:
 * pausar, adelantar o atrasar mueven el mismo reproductor, sin volver a cargar la canción.
 */
final class SpeakerPlayer {
  private static final Logger LOG = LoggerFactory.getLogger("ViciontParlante");
  /** Segundos antes del final en los que se deja abierta, en pausa y en silencio, la siguiente canción. */
  private static final long WARM_MS = 25_000;
  /** Último estado recibido del servidor. {@code position} se midió en {@code received}. */
  record Sync(
      int serial,
      int session,
      boolean loading,
      Track track,
      Track next,
      long position,
      boolean paused,
      long received,
      double x,
      double y,
      double z,
      int radius,
      int volume) {
    long expected() {
      return paused || loading ? position : position + (System.nanoTime() - received) / 1_000_000L;
    }
  }

  final UUID id;
  volatile Sync sync;
  private long seen;
  private Session session;
  /** La siguiente canción de la cola, ya abierta y en pausa para que entre al instante. */
  private Session upcoming;
  private int revision;
  private boolean dirty;
  private int failedSession = Integer.MIN_VALUE;
  private String failure = "";

  SpeakerPlayer(UUID id) {
    this.id = id;
  }

  void accept(Sync next) {
    Sync old = sync;
    sync = next;
    seen = System.nanoTime();
    dirty = true;
    boolean other = old == null || old.session() != next.session() || !old.track().equals(next.track());
    if (other) {
      failedSession = Integer.MIN_VALUE;
      restart();
    } else if (session == null && failedSession != next.session()) restart();
    if (next.next() != null && (old == null || !next.next().equals(old.next())))
      Resolver.get().prefetch(next.next());
  }

  private void restart() {
    if (session != null) session.close();
    session = null;
    Sync s = sync;
    if (s == null || s.expected() >= s.track().seconds() * 1000L - 1000) return;
    Session warm = upcoming;
    upcoming = null;
    if (warm != null && warm.track.equals(s.track()) && !warm.failed) {
      // La canción ya estaba abierta: solo hay que dejar que siga al servidor.
      warm.adopt(s.session());
      session = warm;
      return;
    }
    if (warm != null) warm.close();
    session = new Session(s.session(), s.track(), false);
    session.load(0);
  }

  /** Abre la siguiente canción poco antes de que acabe la actual; la descarta si la cola cambia. */
  private void warmNext() {
    Sync s = sync;
    Track next = s == null ? null : s.next();
    if (upcoming != null && (next == null || !upcoming.track.equals(next) || upcoming.failed)) {
      upcoming.close();
      upcoming = null;
    }
    Session current = session;
    if (next == null || upcoming != null || current == null || current.player == null || s.loading() || s.paused())
      return;
    if (next.equals(s.track()) || s.track().seconds() * 1000L - s.expected() > WARM_MS) return;
    upcoming = new Session(-1, next, true);
    upcoming.load(0);
  }

  /** Devuelve false cuando el servidor dejó de enviar este parlante. */
  boolean tick(MinecraftClient client) {
    if (System.nanoTime() - seen > 6_000_000_000L) {
      close();
      return false;
    }
    warmNext();
    if (upcoming != null) upcoming.tick();
    Session s = session;
    if (s == null) return true;
    if (s.failed) {
      failure = s.status;
      failedSession = s.id;
      s.close();
      session = null;
      return true;
    }
    s.tick();
    return true;
  }

  void close() {
    if (session != null) session.close();
    if (upcoming != null) upcoming.close();
    session = null;
    upcoming = null;
  }

  /** Volumen según la distancia: completo junto al parlante y nulo al llegar al radio. */
  float gain() {
    MinecraftClient client = MinecraftClient.getInstance();
    Sync s = sync;
    if (client.player == null || s == null) return 0;
    double d = client.player.getEyePos().distanceTo(new Vec3d(s.x(), s.y(), s.z()));
    double r = Math.max(3, s.radius());
    double g = d <= 1.5 ? 1 : Math.clamp(1 - (d - 1.5) / (r - 1.5), 0, 1);
    return (float) (g * Math.clamp(s.volume(), 0, 100) / 100.0);
  }

  /** Estado de la reproducción en este PC, o null si no hay nada que decir. */
  String status() {
    Session s = session;
    Sync current = sync;
    if (s != null) return s.status;
    if (current != null && failedSession == current.session()) return failure;
    return null;
  }

  /** Barras decorativas mientras suena (WaterMedia no expone el espectro). */
  float band(int i) {
    Session s = session;
    if (s == null || s.player == null || !s.player.playing()) return 0;
    double t = s.player.time() / 1000.0;
    double v = 0.55 + 0.25 * Math.sin(t * (2.1 + i * 0.37) + i * 1.7) + 0.2 * Math.sin(t * (5.3 - i * 0.21) + i);
    return (float) Math.clamp(v * (1 - i / 24.0), 0, 1);
  }

  String videoId() {
    Session s = session;
    return s != null ? s.videoId : "";
  }

  /** Una canción concreta en este parlante: sus enlaces posibles y el reproductor de WaterMedia. */
  private final class Session {
    int id;
    final Track track;
    /** Abierta por adelantado: en pausa, sin volumen y sin seguir al servidor hasta que le toque. */
    private boolean warm;
    volatile boolean failed, closed;
    volatile String status = "Cargando audio…";
    volatile String videoId = "";
    private volatile MRL pending;
    private volatile List<URI> options = List.of();
    private volatile Exception first;
    private int next;
    MediaPlayer player;
    private boolean readySent, played, opened, retried;
    private long createdAt;
    private ALEngine engine;
    // Vigilancia: el audio debe sonar y avanzar mientras el servidor dice que suena.
    private long lastTime = -1, movedAt, silentSince, stalledSince, nudgedAt;

    Session(int id, Track track, boolean warm) {
      this.id = id;
      this.track = track;
      this.warm = warm;
    }

    void adopt(int id) {
      this.id = id;
      warm = false;
      readySent = false;
      createdAt = System.nanoTime();
      dirty = true;
    }

    /** Busca en segundo plano el primer enlace que WaterMedia pueda resolver, desde {@code from}. */
    void load(int from) {
      load(from, false);
    }

    /** {@code fresh}: pide a WaterMedia enlaces nuevos para la primera opción (los anteriores fallaron). */
    void load(int from, boolean fresh) {
      Resolver resolver = Resolver.get();
      resolver.audio.execute(
          () -> {
            try {
              if (options.isEmpty()) options = resolver.candidates(track);
              for (int i = from; i < options.size() && !closed; i++) {
                try {
                  MRL mrl = Media.resolve(options.get(i), 25_000, fresh && i == from, () -> closed);
                  next = i + 1;
                  videoId = idOf(options.get(i));
                  pending = mrl;
                  return;
                } catch (InterruptedException e) {
                  return;
                } catch (Exception e) {
                  if (first == null) first = e;
                  LOG.info("No se pudo preparar {} ({}): {}", track.title(), options.get(i), Resolver.describe(e));
                }
              }
              if (closed) return;
              // El vídeo exacto no se puede reproducir en este PC: otra versión de la misma canción.
              if (!track.id().isEmpty() && options.size() == 1) {
                status = "Buscando otra versión…";
                List<URI> more = new ArrayList<>(options);
                try {
                  more.addAll(resolver.alternatives(track));
                } catch (Exception ignored) {
                }
                if (more.size() > options.size()) {
                  int start = options.size();
                  options = List.copyOf(more);
                  load(start);
                  return;
                }
              }
              fail(first != null ? first : new java.io.IOException("Vídeo no disponible"));
            } catch (Exception e) {
              fail(e);
            }
          });
    }

    private void fail(Exception e) {
      if (closed) return;
      status = Resolver.describe(e);
      failed = true;
    }

    /** Hilo del cliente: crea el reproductor cuando hay enlace, ajusta volumen y reloj. */
    void tick() {
      MRL ready = pending;
      if (ready != null && player == null) {
        pending = null;
        try {
          player = Media.player(ready, e -> engine = e);
          player.tolerance(300);
          if (warm) {
            player.volume(0);
            player.startPaused();
          }
          createdAt = System.nanoTime();
          readySent = false;
          opened = false;
          dirty = true;
        } catch (Exception e) {
          if (first == null) first = e;
          load(next);
          return;
        }
      }
      if (player == null) return;
      Sync s = sync;
      if (player.error()) {
        Throwable cause = player.exception();
        if (first == null) first = cause instanceof Exception e ? e : new RuntimeException(cause);
        release();
        LOG.info("Error de audio en {}: {}", track.title(), Resolver.describe(first));
        if (!retried) {
          retried = true;
          status = "Reintentando…";
          load(Math.max(0, next - 1), true);
        } else {
          retried = false;
          status = "Probando otra fuente…";
          load(next);
        }
        return;
      }
      if (warm) {
        // Una canción preparada que no abre no ocupa memoria: se descarta y se cargará al llegar.
        if (!opened && player.status() == MediaPlayer.Status.PAUSED) opened = true;
        if (!opened && System.nanoTime() - createdAt > 12_000_000_000L) {
          release();
          failed = true;
        }
        return;
      }
      player.volume(Math.round(gain() * Settings.volume() * 100));
      if (dirty || ++revision % 20 == 0) {
        dirty = false;
        long duration = track.seconds() * 1000L;
        long at = Math.clamp(s.expected(), 0, duration);
        MediaPlayer.Status target =
            s.loading() || s.paused() ? MediaPlayer.Status.PAUSED : MediaPlayer.Status.PLAYING;
        player.sync(new MediaPlayer.PlayerState(revision, target, at, duration, 1f, false, false));
      }
      MediaPlayer.Status now = player.status();
      if (now == MediaPlayer.Status.PLAYING) status = "Reproduciendo";
      else if (now == MediaPlayer.Status.PAUSED) status = s.paused() ? "En pausa" : "Listo";
      else if (now == MediaPlayer.Status.BUFFERING) status = "Cargando audio…";
      // Avisa al servidor de que aquí ya se puede empezar: la canción no avanza mientras carga.
      if (s.loading() && !readySent && (now == MediaPlayer.Status.PAUSED || now == MediaPlayer.Status.PLAYING)) {
        readySent = true;
        ParlanteClient.send("ready " + SpeakerPlayer.this.id + " " + this.id);
      }
      if (!opened && (now == MediaPlayer.Status.PLAYING || now == MediaPlayer.Status.PAUSED)) {
        opened = true;
        retried = false;
      }
      // El audio no termina de abrir (pase lo que pase en el servidor): primero se piden enlaces
      // nuevos para el mismo vídeo y después se prueba la siguiente opción.
      if (!opened && System.nanoTime() - createdAt > 12_000_000_000L) {
        if (first == null) first = new java.util.concurrent.TimeoutException("tardó demasiado");
        LOG.info("{} no termina de cargar ({}), se reintenta", track.title(), now);
        release();
        if (!retried) {
          retried = true;
          status = "Reintentando…";
          load(Math.max(0, next - 1), true);
        } else {
          retried = false;
          status = "Probando otra fuente…";
          load(next);
        }
        return;
      }
      watch(s, now);
    }

    /**
     * Si el servidor dice que suena pero aquí no se oye (la fuente de OpenAL se quedó parada o el
     * tiempo no avanza), hace lo mismo que pausar y reanudar a mano; si vuelve a pasar enseguida,
     * reabre el audio en el mismo punto.
     */
    private void watch(Sync s, MediaPlayer.Status now) {
      long t = System.nanoTime();
      boolean shouldPlay = !s.loading() && !s.paused() && s.expected() < track.seconds() * 1000L - 3000;
      if (now == MediaPlayer.Status.PLAYING) played = true;
      if (!shouldPlay || now != MediaPlayer.Status.PLAYING) {
        silentSince = 0;
        lastTime = -1;
      } else {
        long time = player.time();
        if (time != lastTime) {
          if (lastTime < 0 || time > lastTime) movedAt = t;
          lastTime = time;
        }
        boolean frozen = t - movedAt > 2_000_000_000L;
        boolean silent = engine != null && sourceStopped(engine);
        silentSince = !(frozen || silent) ? 0 : silentSince == 0 ? t : silentSince;
      }
      // Lleva demasiado tiempo cargando a mitad de canción (la conexión se quedó colgada).
      boolean waiting = shouldPlay && played && now != MediaPlayer.Status.PLAYING && now != MediaPlayer.Status.PAUSED;
      stalledSince = !waiting ? 0 : stalledSince == 0 ? t : stalledSince;

      boolean silentTooLong = silentSince != 0 && t - silentSince > 1_500_000_000L;
      boolean stalledTooLong = stalledSince != 0 && t - stalledSince > 12_000_000_000L;
      if (!silentTooLong && !stalledTooLong) return;
      silentSince = 0;
      stalledSince = 0;
      if (silentTooLong && t - nudgedAt > 20_000_000_000L) {
        nudgedAt = t;
        LOG.info("El audio de {} dejó de sonar: se reanuda", track.title());
        player.pause(); // el seguimiento del servidor lo reanuda en el siguiente paso
        return;
      }
      LOG.info("El audio de {} sigue sin sonar: se vuelve a abrir", track.title());
      nudgedAt = 0;
      played = false;
      release();
      status = "Reconectando audio…";
      load(Math.max(0, next - 1), true);
    }
    private void release() {
      if (player != null) player.release();
      player = null;
    }

    void close() {
      closed = true;
      release();
    }
  }

  /** La fuente de OpenAL del reproductor no está sonando. Se consulta desde el hilo del juego. */
  private static boolean sourceStopped(ALEngine engine) {
    try {
      int source = engine.source();
      return source != 0 && AL10.alGetSourcei(source, AL10.AL_SOURCE_STATE) != AL10.AL_PLAYING;
    } catch (RuntimeException | LinkageError e) {
      return false;
    }
  }

  private static String idOf(URI uri) {
    String q = uri.getRawQuery();
    return q != null && q.startsWith("v=") && Track.ID.matcher(q.substring(2)).matches() ? q.substring(2) : "";
  }
}
