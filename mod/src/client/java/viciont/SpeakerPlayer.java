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
import org.watermedia.api.player.PlayerAPI;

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
      int volume,
      long length) {
    long expected() {
      return paused || loading ? position : position + (System.nanoTime() - received) / 1_000_000L;
    }

    /** Duración en ms: la real del audio si alguien la midió, o la de la ficha de la canción. */
    long end() {
      return length > 0 ? length : track.seconds() * 1000L;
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
  /** Si la canción sigue sonando para otros, aquí se vuelve a intentar una vez pasado este momento. */
  private long retryAt;
  private boolean retriedFailure;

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
      retriedFailure = false;
      restart();
    } else if (session == null && failedSession != next.session()) restart();
    if (next.next() != null && (old == null || !next.next().equals(old.next())))
      Resolver.get().prefetch(next.next());
  }

  private void restart() {
    if (session != null) session.close();
    session = null;
    Sync s = sync;
    if (s == null || s.expected() >= s.end() - 1000) return;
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
    if (next.equals(s.track()) || s.end() - s.expected() > WARM_MS) return;
    upcoming = new Session(-1, next, true);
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
    Sync current = sync;
    if (s == null) {
      // Otros jugadores sí la oyen (el servidor la reproduce): un segundo intento al rato.
      if (current != null && failedSession == current.session() && !retriedFailure && !current.loading()
          && System.nanoTime() > retryAt) {
        retriedFailure = true;
        failedSession = Integer.MIN_VALUE;
        restart();
      }
      return true;
    }
    if (s.failed) {
      failure = s.status;
      failedSession = s.id;
      retryAt = System.nanoTime() + 20_000_000_000L;
      s.close();
      session = null;
      // El servidor salta la canción si nadie cerca la puede reproducir.
      ParlanteClient.send("fail " + id + " " + s.id);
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

  /**
   * Minecraft va a apagar su motor de sonido (F3+T, otros auriculares o al salir). Su OpenAL aún
   * funciona, así que el audio se suelta ya, limpio; luego se vuelve a abrir en el sonido nuevo.
   */
  void soundStopping() {
    if (session != null) session.suspend();
    if (upcoming != null) upcoming.suspend();
  }

  /** Volumen según la distancia: completo junto al parlante y nulo al llegar al radio. */
  float gain() {
    MinecraftClient client = MinecraftClient.getInstance();
    Sync s = sync;
    if (client.player == null || s == null) return 0;
    double d = client.player.getEyePos().distanceTo(new Vec3d(s.x(), s.y(), s.z()));
    double r = Math.max(3, s.radius());
    // El oído nota los cambios de volumen en proporción, no en cantidad: con una bajada en línea
    // recta, al 90 % del radio aún se oye bastante y en el último bloque se corta de golpe. Con la
    // curva al cuadrado el volumen se va apagando poco a poco y llega a cero sin saltos.
    double inner = Math.min(2.5, r * 0.15);
    double x = Math.clamp((d - inner) / (r - inner), 0, 1);
    double g = (1 - x) * (1 - x);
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

  /**
   * Una canción concreta en este parlante. Todo avanza en el hilo del juego sin bloquear nada: se
   * piden a WaterMedia los enlaces posibles (que él resuelve en sus propios hilos), se mira en cada
   * tick cuál está listo y con el primero se abre el reproductor, como hace ViciontMedia.
   */
  private final class Session {
    /**
     * Canciones de Spotify: si una versión tarda más que esto, se pide también la siguiente y gana
     * la que llegue antes. Nunca con un enlace de YouTube concreto: sonaría otro vídeo.
     */
    private static final long HEDGE_NS = 6_000_000_000L;
    /** Un enlace que WaterMedia no resuelve en este tiempo se da por perdido. */
    private static final long RESOLVE_NS = 20_000_000_000L;
    /** Desde que hay enlace hasta que el audio está abierto. */
    private static final long OPEN_NS = 7_000_000_000L;
    /** Si el audio tarda en abrir, a partir de aquí se va resolviendo ya la siguiente opción. */
    private static final long SPARE_NS = 3_000_000_000L;

    int id;
    final Track track;
    /** Abierta por adelantado: en pausa, sin volumen y sin seguir al servidor hasta que le toque. */
    private boolean warm;
    volatile boolean failed, closed;
    volatile String status;
    volatile String videoId = "";
    /** Enlaces posibles, en orden. Null mientras se buscan. */
    private volatile List<URI> options;
    private volatile boolean searching;
    private volatile Exception first;
    private boolean extended;
    private int next;
    private final List<Attempt> attempts = new ArrayList<>(2);
    private long launchedAt;
    /** Opción con la que se abrió el reproductor actual. */
    private int current = -1;
    /** El enlace del reproductor actual se acaba de resolver: pedirlo otra vez no arreglaría nada. */
    private boolean justResolved, spare;
    MediaPlayer player;
    private boolean readySent, played, opened, retried;
    private long createdAt;
    /** Tiempos para el registro: cuándo empezó a cargar y cuánto tardó en tener enlace. */
    private long bornAt = System.nanoTime();
    private long linkMs = -1;
    private ALEngine engine;
    /** Contexto de OpenAL en el que se creó el reproductor: si cambia, su sonido ya no existe. */
    private long context;
    // Vigilancia: el audio debe sonar y avanzar mientras el servidor dice que suena.
    private long lastTime = -1, movedAt, silentSince, stalledSince, nudgedAt;

    /** Un enlace que WaterMedia está resolviendo. */
    private static final class Attempt {
      final int index;
      MRL mrl;
      final long started = System.nanoTime();
      final boolean cached;
      boolean reloaded;

      Attempt(int index, MRL mrl) {
        this.index = index;
        this.mrl = mrl;
        cached = mrl.status().loaded();
      }
    }

    Session(int id, Track track, boolean warm) {
      this.id = id;
      this.track = track;
      this.warm = warm;
      boolean search = track.url().isEmpty() && track.id().isEmpty();
      status = search ? "Buscando canción…" : "Cargando audio…";
      if (!search) {
        try {
          options = Resolver.get().candidates(track); // sin red: el enlace ya se sabe
        } catch (Exception e) {
          options = List.of();
        }
      }
    }

    void adopt(int id) {
      this.id = id;
      warm = false;
      readySent = false;
      createdAt = System.nanoTime();
      dirty = true;
    }

    /** Busca la canción en YouTube (solo las de Spotify), en segundo plano y una sola vez. */
    private void search(boolean alternatives) {
      if (searching) return;
      searching = true;
      Resolver resolver = Resolver.get();
      resolver.workers.execute(
          () -> {
            try {
              List<URI> found = alternatives ? resolver.alternatives(track) : resolver.candidates(track);
              List<URI> merged = new ArrayList<>(options == null ? List.of() : options);
              for (URI uri : found) if (!merged.contains(uri)) merged.add(uri);
              options = List.copyOf(merged);
            } catch (Exception e) {
              if (first == null) first = e;
              if (options == null) options = List.of();
            } finally {
              searching = false;
            }
          });
    }

    /** Pide a WaterMedia la opción {@code i}. Devuelve el enlace en caché si ya lo tiene. */
    private void launch(int i, boolean fresh) {
      MRL mrl = PlayerAPI.mrl(options.get(i));
      if (fresh || mrl.status().regenerable()) mrl = mrl.reload();
      attempts.add(new Attempt(i, mrl));
      if (player == null && !status.startsWith("Probando") && !status.startsWith("Reintentando")
          && !status.startsWith("Reconectando")) status = "Preparando audio…";
      launchedAt = System.nanoTime();
      if (i >= next) next = i + 1;
    }

    /** Hilo del cliente: avanza la carga, crea el reproductor, ajusta volumen y reloj. */
    void tick() {
      if (closed) return;
      // Por si el aviso de que se apagaba el sonido no llegó: el reproductor quedó en el viejo.
      if (player != null && context != Media.context()) suspend();
      if (player == null && !resolve()) return;
      if (player == null) return;
      Sync s = sync;
      if (player.error()) {
        Throwable cause = player.exception();
        if (first == null) first = cause instanceof Exception e ? e : new RuntimeException(cause);
        LOG.info("Error de audio en {}: {}", track.title(), Resolver.describe(first));
        retry();
        return;
      }
      if (warm) {
        // Una canción preparada que no abre no ocupa memoria: se descarta y se cargará al llegar.
        if (!opened && player.status() == MediaPlayer.Status.PAUSED) opened = true;
        if (!opened && System.nanoTime() - createdAt > OPEN_NS) {
          release();
          failed = true;
        }
        return;
      }
      // Mientras el servidor espera a que alguien la tenga lista, aquí ya suena en silencio desde el
      // principio y el reloj sigue al propio audio: así se sabe cuándo suena de verdad.
      boolean starting = s.loading() && !s.paused();
      player.volume(starting ? 0 : Math.round(gain() * Settings.volume() * 100));
      long real = player.duration();
      long duration = real > 0 ? real : s.end();
      if (starting) {
        // Desde el principio o, si el parlante se quedó a mitad tras un reinicio, desde ese punto.
        long at = Math.clamp(Math.max(s.expected(), player.time()), 0, duration);
        player.sync(new MediaPlayer.PlayerState(
            ++revision, MediaPlayer.Status.PLAYING, at, duration, 1f, false, false));
      } else if (dirty || ++revision % 20 == 0) {
        dirty = false;
        long at = Math.clamp(s.expected(), 0, duration);
        MediaPlayer.Status target =
            s.loading() || s.paused() ? MediaPlayer.Status.PAUSED : MediaPlayer.Status.PLAYING;
        player.sync(new MediaPlayer.PlayerState(revision, target, at, duration, 1f, false, false));
      }
      MediaPlayer.Status now = player.status();
      if (starting && now != MediaPlayer.Status.ERROR) status = "Cargando audio…";
      else if (now == MediaPlayer.Status.PLAYING) status = "Reproduciendo";
      else if (now == MediaPlayer.Status.PAUSED) status = s.paused() ? "En pausa" : "Listo";
      else if (now == MediaPlayer.Status.BUFFERING) status = "Cargando audio…";
      // Avisa al servidor cuando el audio ya avanza (o está abierto, si la pusieron en pausa): la
      // canción y la barra no se mueven hasta entonces. Manda por dónde va y lo que dura de verdad.
      long time = player.time();
      boolean heard = s.paused() ? now == MediaPlayer.Status.PAUSED || now == MediaPlayer.Status.PLAYING
          : now == MediaPlayer.Status.PLAYING && time >= s.expected() + 150;
      if (s.loading() && !readySent && heard) {
        readySent = true;
        ParlanteClient.send("ready " + SpeakerPlayer.this.id + " " + this.id + " "
            + Math.max(0, time) + " " + Math.max(0, real));
      }
      if (!opened && (now == MediaPlayer.Status.PLAYING || now == MediaPlayer.Status.PAUSED)) {
        opened = true;
        retried = false;
        LOG.info("«{}» lista en {} ms (enlace de WaterMedia en {} ms, apertura del audio en {} ms)",
            track.title(), (System.nanoTime() - bornAt) / 1_000_000, linkMs,
            (System.nanoTime() - createdAt) / 1_000_000);
      }
      // Tarda en abrir: la siguiente opción se va resolviendo por si hace falta.
      if (!opened && !spare && System.nanoTime() - createdAt > SPARE_NS) {
        spare = true;
        List<URI> list = options;
        if (list != null && next < list.size()) Media.preload(list.get(next));
      }
      // El audio no termina de abrir (pase lo que pase en el servidor).
      if (!opened && System.nanoTime() - createdAt > OPEN_NS) {
        if (first == null) first = new java.util.concurrent.TimeoutException("tardó demasiado");
        LOG.info("{} no termina de abrir ({}), se reintenta", track.title(), now);
        retry();
        return;
      }
      watch(s, now);
    }

    /**
     * Mientras no hay reproductor: lanza y vigila las peticiones a WaterMedia. Devuelve false si no
     * hay nada más que hacer en este tick.
     */
    private boolean resolve() {
      List<URI> list = options;
      if (list == null) {
        search(false);
        return false;
      }
      long t = System.nanoTime();
      // Sin sonido en el juego (reiniciándose o sin dispositivo) no se abre nada: se espera.
      boolean sound = Media.context() != 0;
      for (var it = attempts.iterator(); it.hasNext(); ) {
        Attempt a = it.next();
        MRL.Status st = a.mrl.status();
        if (st == MRL.Status.FETCHING) {
          if (t - a.started > RESOLVE_NS) {
            if (first == null) first = new java.util.concurrent.TimeoutException("WaterMedia tardó demasiado");
            LOG.info("{}: {} no responde", track.title(), options.get(a.index));
            it.remove();
          }
          continue;
        }
        if (st.loaded() && a.mrl.sourceCount() > 0) {
          if (!sound) continue;
          if (open(a)) return true;
          it.remove();
          continue;
        }
        // Caducado mientras esperaba: se pide de nuevo una vez.
        if (!st.failed() && !a.reloaded) {
          a.reloaded = true;
          a.mrl = a.mrl.reload();
          continue;
        }
        Throwable cause = a.mrl.exception();
        if (first == null) first = cause instanceof Exception e ? e : new java.io.IOException("Vídeo no disponible", cause);
        LOG.info("No se pudo preparar {} ({}): {}", track.title(), options.get(a.index), Resolver.describe(first));
        it.remove();
      }
      list = options;
      boolean more = next < list.size();
      boolean searched = track.id().isEmpty() && track.url().isEmpty();
      boolean slow = searched && !attempts.isEmpty() && t - launchedAt > HEDGE_NS;
      // El vídeo exacto no se puede reproducir: se busca otra versión de la misma canción.
      if (!extended && !track.id().isEmpty() && !more && attempts.isEmpty()) {
        extended = true;
        search(true);
      }
      if (more && (attempts.isEmpty() || (slow && attempts.size() < 2))) {
        if (attempts.isEmpty() && next > 0) status = "Probando otra versión…";
        launch(next, false);
      }
      if (attempts.isEmpty() && !more && !searching) {
        fail(first != null ? first : new java.io.IOException("Vídeo no disponible"));
      }
      return false;
    }

    /** Abre el reproductor con un enlace ya resuelto. Las demás peticiones siguen en la caché de WaterMedia. */
    private boolean open(Attempt a) {
      try {
        player = Media.player(a.mrl, e -> engine = e);
      } catch (Exception e) {
        if (first == null) first = e;
        return false;
      }
      attempts.clear();
      context = Media.context();
      current = a.index;
      justResolved = !a.cached || a.reloaded;
      if (linkMs < 0) linkMs = (System.nanoTime() - bornAt) / 1_000_000;
      spare = false;
      videoId = idOf(options.get(a.index));
      // Correcciones solo cuando de verdad se nota: cada salto corta el audio un instante.
      player.tolerance(2000);
      if (warm) {
        player.volume(0);
        player.startPaused();
      }
      createdAt = System.nanoTime();
      readySent = false;
      opened = false;
      dirty = true;
      status = "Cargando audio…";
      return true;
    }

    /** El reproductor falló o no abre: primero enlaces nuevos del mismo vídeo, luego la siguiente opción. */
    private void retry() {
      int index = current;
      boolean fresh = justResolved;
      release();
      if (!retried && index >= 0 && !fresh) {
        retried = true;
        status = "Reintentando…";
        launch(index, true);
      } else {
        retried = false;
        status = "Probando otra versión…";
      }
    }

    private void fail(Exception e) {
      if (closed) return;
      status = Resolver.describe(e);
      failed = true;
    }

    /**
     * Si el servidor dice que suena pero aquí no se oye (la fuente de OpenAL se quedó parada o el
     * tiempo no avanza), hace lo mismo que pausar y reanudar a mano; si vuelve a pasar enseguida,
     * reabre el audio en el mismo punto.
     */
    private void watch(Sync s, MediaPlayer.Status now) {
      long t = System.nanoTime();
      boolean shouldPlay = !s.loading() && !s.paused() && s.expected() < s.end() - 3000;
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
        boolean frozen = t - movedAt > 2_500_000_000L;
        boolean silent = engine != null && sourceStopped(engine);
        silentSince = !(frozen || silent) ? 0 : silentSince == 0 ? t : silentSince;
      }
      // Lleva demasiado tiempo cargando a mitad de canción (la conexión se quedó colgada).
      boolean waiting = shouldPlay && played && now != MediaPlayer.Status.PLAYING && now != MediaPlayer.Status.PAUSED;
      stalledSince = !waiting ? 0 : stalledSince == 0 ? t : stalledSince;

      boolean silentTooLong = silentSince != 0 && t - silentSince > 2_500_000_000L;
      boolean stalledTooLong = stalledSince != 0 && t - stalledSince > 10_000_000_000L;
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
      int index = current;
      nudgedAt = 0;
      played = false;
      release();
      status = "Reconectando audio…";
      bornAt = System.nanoTime();
      linkMs = 0;
      if (index >= 0) launch(index, true);
    }

    /**
     * El sonido del juego se apaga o ya cambió: se suelta el reproductor y se vuelve a pedir el mismo
     * enlace (WaterMedia ya lo tiene, no hace falta red); se abre en cuanto vuelva a haber sonido y
     * sigue al servidor desde donde va la canción.
     */
    void suspend() {
      if (player == null) return;
      int index = current;
      LOG.info("El sonido del juego se reinició: se vuelve a abrir «{}»", track.title());
      release();
      played = false;
      retried = false;
      nudgedAt = 0;
      silentSince = 0;
      stalledSince = 0;
      lastTime = -1;
      status = "Reconectando audio…";
      bornAt = System.nanoTime();
      linkMs = 0;
      if (index >= 0) launch(index, false);
    }

    private void release() {
      MediaPlayer old = player;
      player = null;
      engine = null;
      current = -1;
      Media.release(old);
    }

    void close() {
      closed = true;
      attempts.clear();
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
