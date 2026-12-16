package viciont;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.Vec3d;
import org.watermedia.api.player.MRL;
import org.watermedia.api.player.MediaPlayer;

/**
 * Un parlante que este cliente oye. WaterMedia reproduce el audio y sigue el reloj del servidor:
 * pausar, adelantar o atrasar mueven el mismo reproductor, sin volver a cargar la canción.
 */
final class SpeakerPlayer {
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
    session = new Session(s.session(), s.track());
    session.load(0);
  }

  /** Devuelve false cuando el servidor dejó de enviar este parlante. */
  boolean tick(MinecraftClient client) {
    if (System.nanoTime() - seen > 6_000_000_000L) {
      close();
      return false;
    }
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
    session = null;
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
    final int id;
    final Track track;
    volatile boolean failed, closed;
    volatile String status = "Cargando audio…";
    volatile String videoId = "";
    private volatile MRL pending;
    private volatile List<URI> options = List.of();
    private volatile Exception first;
    private int next;
    MediaPlayer player;
    private boolean readySent;
    private long createdAt;

    Session(int id, Track track) {
      this.id = id;
      this.track = track;
    }

    /** Busca en segundo plano el primer enlace que WaterMedia pueda resolver, desde {@code from}. */
    void load(int from) {
      Resolver resolver = Resolver.get();
      resolver.workers.execute(
          () -> {
            try {
              if (options.isEmpty()) options = resolver.candidates(track);
              for (int i = from; i < options.size() && !closed; i++) {
                try {
                  MRL mrl = Media.resolve(options.get(i), 90_000);
                  next = i + 1;
                  videoId = idOf(options.get(i));
                  pending = mrl;
                  return;
                } catch (InterruptedException e) {
                  return;
                } catch (Exception e) {
                  if (first == null) first = e;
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
          player = Media.player(ready);
          player.tolerance(300);
          createdAt = System.nanoTime();
          readySent = false;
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
        status = "Probando otra fuente…";
        load(next);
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
      if (!readySent && System.nanoTime() - createdAt > 60_000_000_000L) {
        if (first == null) first = new java.util.concurrent.TimeoutException("tardó demasiado");
        release();
        load(next);
      }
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

  private static String idOf(URI uri) {
    String q = uri.getRawQuery();
    return q != null && q.startsWith("v=") && Track.ID.matcher(q.substring(2)).matches() ? q.substring(2) : "";
  }
}
