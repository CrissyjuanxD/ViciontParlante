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
 * Un parlante que este cliente oye, o la canción de un efecto de ViciontEffects, que es lo mismo
 * pero sin sitio: suena igual de fuerte esté donde esté el jugador. WaterMedia reproduce el audio
 * y sigue el reloj del servidor: pausar, adelantar o atrasar mueven el mismo reproductor, sin
 * volver a cargar la canción.
 *
 * <p>Cada canción de YouTube le cuesta a WaterMedia una ejecución de yt-dlp (de 5 a 10 s en un PC
 * modesto, y mucho más si hay varias a la vez, porque solo tiene cuatro hilos y no se pueden
 * cancelar). Por eso aquí se pide un enlace cada vez, sin versiones de reserva en paralelo, y la
 * siguiente canción se prepara una sola vez cuando la actual ya suena.
 */
final class SpeakerPlayer {
  private static final Logger LOG = LoggerFactory.getLogger("ViciontParlante");
  /** Segundos antes del final en los que se deja abierta, en pausa y en silencio, la siguiente canción. */
  private static final long WARM_MS = 25_000;
  /** La siguiente canción se empieza a preparar cuando la actual lleva esto sonando. */
  private static final long PREFETCH_AFTER_NS = 3_000_000_000L;
  /** Lo que tarda en apagarse la canción de un efecto que se acaba. */
  private static final double FADE_NS = 1.25e9;
  /** Si no la oigo pero los demás sí, se vuelve a intentar tras estas esperas. */
  private static final long[] RETRY_NS = {15_000_000_000L, 30_000_000_000L, 60_000_000_000L};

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
      long length,
      String link) {
    /** Es la canción de un efecto: no sale de ningún sitio ni baja con la distancia. */
    boolean effect() {
      return !link.isEmpty();
    }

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
  /** Siguiente canción que ya no se intenta abrir por adelantado (falló al prepararla). */
  private Track warmFailed;
  /** Siguiente canción cuyo enlace ya se pidió. */
  private Track prefetched;
  private int revision;
  private boolean dirty;
  private int failedSession = Integer.MIN_VALUE;
  private String failure = "";
  /** Si la canción sigue sonando para otros, aquí se vuelve a intentar. */
  private long retryAt;
  private int retries;
  /** Desde cuándo se está apagando; 0 si no. */
  private long fadeAt;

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
      retries = 0;
      restart();
    } else if (session == null && failedSession != next.session()) restart();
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

  /**
   * Prepara la siguiente canción: su enlace en cuanto la actual ya suena, y el reproductor (en
   * pausa) poco antes de que acabe. Si la cola cambia, lo preparado se descarta.
   */
  private void prepareNext() {
    Sync s = sync;
    Track next = s == null ? null : s.next();
    if (upcoming != null && (next == null || !upcoming.track.equals(next) || upcoming.failed)) {
      if (upcoming.failed) warmFailed = upcoming.track;
      upcoming.close();
      upcoming = null;
    }
    Session current = session;
    if (next == null || current == null || !current.audible() || s.loading() || s.paused()) return;
    if (next.equals(s.track())) return;
    if (!next.equals(prefetched) && current.audibleFor() > PREFETCH_AFTER_NS) {
      prefetched = next;
      Resolver.get().prefetch(next);
    }
    if (upcoming == null && !next.equals(warmFailed) && s.end() - s.expected() <= WARM_MS)
      upcoming = new Session(-1, next, true);
  }

  /** Devuelve false cuando el servidor dejó de enviar este parlante. */
  boolean tick(MinecraftClient client) {
    if (System.nanoTime() - seen > 6_000_000_000L || fade() <= 0) {
      close();
      return false;
    }
    prepareNext();
    if (upcoming != null) upcoming.tick();
    Session s = session;
    Sync current = sync;
    if (s == null) {
      // Otros jugadores sí la oyen (el servidor la reproduce): se vuelve a intentar al rato.
      if (current != null && failedSession == current.session() && retries < RETRY_NS.length
          && !current.loading() && System.nanoTime() > retryAt) {
        retries++;
        failedSession = Integer.MIN_VALUE;
        LOG.info("Se vuelve a intentar «{}» (intento {})", current.track().title(), retries + 1);
        restart();
      }
      return true;
    }
    if (s.failed) {
      failure = s.status;
      failedSession = s.id;
      retryAt = System.nanoTime() + RETRY_NS[Math.min(retries, RETRY_NS.length - 1)];
      s.close();
      session = null;
      // El servidor salta la canción si nadie cerca la puede reproducir.
      ParlanteClient.send("fail " + id + " " + s.id + (current != null && current.effect() ? " " + failure : ""));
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

  void fadeOut() {
    if (fadeAt == 0) fadeAt = System.nanoTime();
  }

  private double fade() {
    return fadeAt == 0 ? 1 : 1 - (System.nanoTime() - fadeAt) / FADE_NS;
  }

  /** El reproductor que suena ahora, o null. */
  ALEngine engine() {
    Session s = session;
    return s == null ? null : s.engine;
  }

  /** Cuánto manda su música en las luces: primero la de un efecto y, si no, el parlante que más se oye. 0 si no suena. */
  float lead() {
    Session s = session;
    Sync now = sync;
    if (s == null || now == null || s.engine == null || !s.audible() || now.loading() || now.paused() || fadeAt != 0)
      return 0;
    return (now.effect() ? 2 : 0) + gain();
  }

  /** Por qué segundo va, si es la canción de un efecto con ese enlace y se está oyendo; si no, -1. */
  double second(String link) {
    Session s = session;
    Sync now = sync;
    if (s == null || now == null || !now.link().equals(link) || now.loading() || fadeAt != 0) return -1;
    return s.audible() && s.player.playing() ? s.player.time() / 1000.0 : -1;
  }

  /** Volumen según la distancia: completo junto al parlante y nulo al llegar al radio. */
  float gain() {
    MinecraftClient client = MinecraftClient.getInstance();
    Sync s = sync;
    if (client.player == null || s == null) return 0;
    if (s.effect()) return (float) (Math.max(0, fade()) * Math.clamp(s.volume(), 0, 100) / 100.0);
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

  /** Este PC ya oye la canción (o la tiene lista, en pausa). */
  boolean hearing() {
    Session s = session;
    return s != null && s.audible();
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
   * pide a WaterMedia un enlace (él lo resuelve en sus propios hilos), se mira en cada tick si ya
   * está listo y se abre el reproductor, como hace ViciontMedia. Solo si ese enlace falla se pasa
   * al siguiente.
   */
  private final class Session {
    /** WaterMedia corta yt-dlp a los 120 s: mientras siga trabajando, no se abandona el enlace. */
    private static final long RESOLVE_NS = 110_000_000_000L;
    /** Desde que hay enlace hasta que el audio está abierto. */
    private static final long OPEN_NS = 12_000_000_000L;
    /**
     * Una canción que no estaba preparada se pide tras este momento: quien salta canciones seguidas
     * no deja tras de sí un yt-dlp por cada una (no se pueden cancelar).
     */
    private static final long SETTLE_NS = 700_000_000L;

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
    /** Ya se buscaron otras versiones porque el vídeo exacto no se pudo reproducir. */
    private boolean extended;
    /** Opción que se está probando y su enlace en WaterMedia (null si aún no se pidió). */
    private int index;
    private MRL mrl;
    private long requestedAt;
    /** El enlace de esta opción ya se pidió de nuevo (el de la caché no sonó). */
    private boolean refreshed;
    MediaPlayer player;
    private boolean readySent, held, played, opened;
    private final long createdAt = System.nanoTime();
    private long openedAt, audibleSince;
    /** Tiempos para el registro: cuándo empezó a cargar y cuánto tardó en tener enlace. */
    private long bornAt = System.nanoTime();
    private long linkMs = -1;
    private ALEngine engine;
    /** Contexto de OpenAL en el que se creó el reproductor: si cambia, su sonido ya no existe. */
    private long context;
    // Vigilancia: el audio debe sonar y avanzar mientras el servidor dice que suena.
    private long lastTime = -1, movedAt, silentSince, stalledSince, nudgedAt, mutedSince;

    Session(int id, Track track, boolean warm) {
      this.id = id;
      this.track = track;
      this.warm = warm;
      boolean search = track.url().isEmpty() && track.id().isEmpty();
      status = search ? "Buscando canción…" : "Preparando audio…";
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
      held = false;
      dirty = true;
    }

    /** Suena (o está lista en pausa) en este PC. */
    boolean audible() {
      return player != null && audibleSince != 0;
    }

    long audibleFor() {
      return audibleSince == 0 ? 0 : System.nanoTime() - audibleSince;
    }

    /** Se sabe cómo se llama y lo que dura: se puede buscar otra versión si ese vídeo no va. */
    private boolean known() {
      return !track.title().isEmpty() && track.seconds() < Track.UNKNOWN;
    }

    /** Busca la canción en YouTube (solo las de Spotify, u otra versión), en segundo plano. */
    private void search(boolean alternatives) {
      if (searching) return;
      searching = true;
      Resolver resolver = Resolver.get();
      String link = sync.link();
      resolver.workers.execute(
          () -> {
            try {
              List<URI> found = alternatives ? resolver.alternatives(track)
                  : known() || link.isEmpty() ? resolver.candidates(track) : resolver.candidates(link);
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

    /** Pide a WaterMedia la opción actual. Devuelve al momento el enlace en caché si ya lo tiene. */
    private void request(boolean fresh) {
      URI uri = options.get(index);
      mrl = Media.request(uri, fresh);
      requestedAt = System.nanoTime();
      if (player == null && !status.startsWith("Probando") && !status.startsWith("Reintentando")
          && !status.startsWith("Reconectando")) status = "Preparando audio…";
    }

    /** La opción actual no vale: se pasa a la siguiente. */
    private void skip() {
      index++;
      mrl = null;
      refreshed = false;
      status = "Probando otra versión…";
    }

    /** Hilo del cliente: avanza la carga, crea el reproductor, ajusta volumen y reloj. */
    void tick() {
      if (closed) return;
      // Por si el aviso de que se apagaba el sonido no llegó: el reproductor quedó en el viejo.
      if (player != null && context != Media.context()) suspend();
      if (player == null) {
        resolve();
        if (player == null) return;
      }
      Sync s = sync;
      if (player.error()) {
        Throwable cause = player.exception();
        Exception error = cause instanceof Exception e ? e : new RuntimeException(cause);
        if (first == null) first = error;
        LOG.info("Error de audio en {}: {}", track.title(), Resolver.describe(error));
        retry();
        return;
      }
      // Abrió pero sin pista de audio: YouTube rechazó el audio (HTTP 403) y WaterMedia se quedó
      // con la imagen. Se pide un enlace nuevo al momento en vez de esperar en silencio.
      long t = System.nanoTime();
      boolean mute = player.canPlay() && player.audioTrack() == null;
      mutedSince = !mute ? 0 : mutedSince == 0 ? t : mutedSince;
      if (mutedSince != 0 && t - mutedSince > 400_000_000L) {
        if (first == null) first = new java.io.IOException("El audio no llegó");
        LOG.info("«{}» abrió sin audio (YouTube rechazó la pista), se pide de nuevo", track.title());
        retry();
        return;
      }
      if (warm) {
        // Una canción preparada que no abre no ocupa memoria: se descarta y se cargará al llegar.
        if (!opened && player.status() == MediaPlayer.Status.PAUSED && player.audioTrack() != null) {
          opened = true;
          audibleSince = t;
        }
        if (!opened && t - openedAt > OPEN_NS) {
          Media.stale(options.get(index));
          release();
          failed = true;
        }
        return;
      }
      // Mientras el servidor espera a que todos la tengan lista, aquí ya suena en silencio desde el
      // principio; en cuanto se comprueba que suena, se queda en pausa en ese punto hasta que el
      // servidor la arranque para todos. Así la barra no se mueve antes de oírse.
      boolean starting = s.loading() && !s.paused();
      player.volume(starting ? 0 : Math.round(gain() * (s.effect() ? Effects.volume() : Settings.volume()) * 100));
      long real = player.duration();
      long duration = real > 0 ? real : s.end();
      long expected = Math.clamp(s.expected(), 0, duration);
      if (starting && !readySent) {
        long at = player.time();
        if (at < expected || at > expected + 5000) at = expected;
        player.sync(new MediaPlayer.PlayerState(
            ++revision, MediaPlayer.Status.PLAYING, at, duration, 1f, false, false));
      } else if (starting) {
        if (!held) {
          held = true;
          player.tolerance(100); // vuelve justo al punto de partida para no perder el principio
        }
        player.sync(new MediaPlayer.PlayerState(
            ++revision, MediaPlayer.Status.PAUSED, expected, duration, 1f, false, false));
      } else {
        if (held) {
          held = false;
          player.tolerance(2000);
          dirty = true;
        }
        if (dirty || ++revision % 20 == 0) {
          dirty = false;
          MediaPlayer.Status target =
              s.loading() || s.paused() ? MediaPlayer.Status.PAUSED : MediaPlayer.Status.PLAYING;
          player.sync(new MediaPlayer.PlayerState(++revision, target, expected, duration, 1f, false, false));
        }
      }
      MediaPlayer.Status now = player.status();
      boolean hasAudio = player.audioTrack() != null;
      if (starting && now != MediaPlayer.Status.ERROR) status = readySent ? "Esperando al resto…" : "Cargando audio…";
      else if (now == MediaPlayer.Status.PLAYING) status = "Reproduciendo";
      else if (now == MediaPlayer.Status.PAUSED) status = s.paused() ? "En pausa" : "Listo";
      else if (now == MediaPlayer.Status.BUFFERING) status = "Cargando audio…";
      // Avisa al servidor cuando el audio ya avanza (o está abierto, si la pusieron en pausa): la
      // canción y la barra no se mueven hasta entonces. Manda por dónde va y lo que dura de verdad.
      long time = player.time();
      boolean heard = hasAudio && (s.paused() ? now == MediaPlayer.Status.PAUSED || now == MediaPlayer.Status.PLAYING
          : now == MediaPlayer.Status.PLAYING && time >= expected + 150);
      if (s.loading() && !readySent && heard) {
        readySent = true;
        ParlanteClient.send("ready " + SpeakerPlayer.this.id + " " + this.id + " "
            + Math.max(0, time) + " " + Math.max(0, real));
      }
      if (!opened && hasAudio && (now == MediaPlayer.Status.PLAYING || now == MediaPlayer.Status.PAUSED)) {
        opened = true;
        audibleSince = t;
        LOG.info("«{}» lista en {} ms (enlace de WaterMedia en {} ms, apertura del audio en {} ms)",
            track.title(), (t - bornAt) / 1_000_000, linkMs, (t - openedAt) / 1_000_000);
      }
      // El audio no termina de abrir (pase lo que pase en el servidor).
      if (!opened && t - openedAt > OPEN_NS) {
        if (first == null) first = new java.util.concurrent.TimeoutException("tardó demasiado");
        LOG.info("{} no termina de abrir ({}), se reintenta", track.title(), now);
        retry();
        return;
      }
      watch(s, now);
    }

    /** Mientras no hay reproductor: pide el enlace, espera a WaterMedia y abre en cuanto está. */
    private void resolve() {
      List<URI> list = options;
      if (list == null) {
        search(false);
        return;
      }
      long t = System.nanoTime();
      if (mrl == null) {
        if (index < list.size()) {
          // Lo que no se preparó antes se pide tras un instante, por si la saltan enseguida.
          if (!warm && !Media.requested(list.get(index)) && t - createdAt < SETTLE_NS) return;
          request(false);
        } else if (!extended && !warm && !track.id().isEmpty() && known()) {
          // El vídeo exacto no se puede reproducir: se busca otra versión de la misma canción.
          extended = true;
          status = "Buscando otra versión…";
          search(true);
          return;
        } else {
          if (!searching) fail(first != null ? first : new java.io.IOException("Vídeo no disponible"));
          return;
        }
      }
      MRL.Status st = mrl.status();
      if (st == MRL.Status.FETCHING) {
        if (t - requestedAt > RESOLVE_NS) {
          if (first == null) first = new java.util.concurrent.TimeoutException("WaterMedia tardó demasiado");
          LOG.info("{}: {} no responde", track.title(), list.get(index));
          skip();
        }
        return;
      }
      if (st.loaded() && mrl.sourceCount() > 0) {
        // Sin sonido en el juego (reiniciándose o sin dispositivo) no se abre nada: se espera.
        if (Media.context() == 0) return;
        open();
        return;
      }
      // Caducado mientras esperaba: se pide de nuevo una vez.
      if (!st.failed() && !refreshed) {
        refreshed = true;
        request(true);
        return;
      }
      Throwable cause = mrl.exception();
      if (first == null) first = cause instanceof Exception e ? e : new java.io.IOException("Vídeo no disponible", cause);
      LOG.info("No se pudo preparar {} ({}): {}", track.title(), list.get(index), Resolver.describe(first));
      skip();
    }

    /** Abre el reproductor con el enlace ya resuelto. */
    private void open() {
      try {
        player = Media.player(mrl, e -> engine = e);
      } catch (Exception e) {
        if (first == null) first = e;
        LOG.info("WaterMedia no pudo abrir {}: {}", track.title(), e.toString());
        skip();
        return;
      }
      context = Media.context();
      if (linkMs < 0) linkMs = (System.nanoTime() - bornAt) / 1_000_000;
      videoId = idOf(options.get(index));
      // Correcciones solo cuando de verdad se nota: cada salto corta el audio un instante.
      player.tolerance(2000);
      if (warm) {
        player.volume(0);
        player.startPaused();
      }
      openedAt = System.nanoTime();
      readySent = false;
      held = false;
      opened = false;
      audibleSince = 0;
      mutedSince = 0;
      dirty = true;
      status = "Cargando audio…";
    }

    /**
     * El reproductor falló, abrió sin audio o no abre: primero un enlace nuevo del mismo vídeo (el
     * de la caché pudo caducar o YouTube lo rechazó), luego la siguiente opción.
     */
    private void retry() {
      URI uri = options.get(index);
      release();
      if (warm) {
        // Preparada por adelantado: no se gasta otro yt-dlp; se cargará cuando le toque.
        Media.stale(uri);
        failed = true;
        return;
      }
      if (!refreshed) {
        refreshed = true;
        status = "Reintentando…";
        request(true);
      } else {
        Media.stale(uri);
        skip();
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
      reopen("Reconectando audio…", true);
    }

    /**
     * El sonido del juego se apaga o ya cambió: se suelta el reproductor y se vuelve a pedir el mismo
     * enlace (WaterMedia ya lo tiene, no hace falta red); se abre en cuanto vuelva a haber sonido y
     * sigue al servidor desde donde va la canción.
     */
    void suspend() {
      if (player == null) return;
      LOG.info("El sonido del juego se reinició: se vuelve a abrir «{}»", track.title());
      reopen("Reconectando audio…", false);
    }

    private void reopen(String text, boolean fresh) {
      release();
      played = false;
      nudgedAt = 0;
      silentSince = 0;
      stalledSince = 0;
      lastTime = -1;
      status = text;
      bornAt = System.nanoTime();
      linkMs = 0;
      request(fresh);
    }

    private void release() {
      MediaPlayer old = player;
      player = null;
      engine = null;
      audibleSince = 0;
      Media.release(old);
    }

    void close() {
      closed = true;
      mrl = null;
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
