package viciont;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.entity.ItemDisplay;

/**
 * Estado compartido de un parlante. El servidor no toca audio: lleva una línea de tiempo con el
 * reloj del sistema y los clientes reproducen la canción en el segundo que les indica.
 */
final class Speaker {
  /**
   * Tope de seguridad: si en este tiempo ningún jugador cercano consigue cargarla ni avisa de que
   * no puede, empieza igualmente. WaterMedia corta yt-dlp a los 120 s, así que antes de eso todos
   * habrán respondido.
   */
  static final long LOAD_TIMEOUT = 125_000;
  /** Cuando un jugador ya la tiene lista, se espera a los demás como mucho esto. */
  static final long READY_WAIT = 5_000;

  final UUID id;
  final ItemDisplay display;
  final List<Track> list = new ArrayList<>();
  /** Cambia cada vez que cambia la cola: los clientes solo reciben la lista entera entonces. */
  int revision;
  final List<Integer> bag = new ArrayList<>();
  final Deque<Integer> history = new ArrayDeque<>();
  /** Jugadores que reciben la sincronización de este parlante. */
  final Set<UUID> listeners = new HashSet<>();
  /** Oyentes que no pudieron reproducir la canción actual. Si son todos, se salta. */
  final Set<UUID> failed = new HashSet<>();
  /** Oyentes que ya tienen la canción sonando en silencio, esperando a que empiece para todos. */
  final Set<UUID> ready = new HashSet<>();
  /** Cuándo avisó el primero de ellos (0 si nadie) y la duración real que midió. */
  long firstReady, readyLength;
  /** Canciones seguidas que nadie pudo reproducir: a la quinta se para, para no recorrer toda la cola. */
  int failStreak;

  int radius, volume, index, serial, session;
  /** La canción está parada en 0 hasta que algún cliente la tiene cargada. */
  boolean shuffle, paused, active, dirty, loading;
  /** Si tiene puestas las luces de ViciontEffects, y las que hay encendidas ahora. */
  boolean lit;
  Luces shining;
  long anchor, pausedAt, idle, nextAction, searchingUntil, loadingSince;
  /** Lo que dura de verdad el audio que suena (lo mide el mod al abrirlo); 0 si no se sabe. */
  long length;
  /** Segundo (ms) desde el que empieza la canción que se está cargando: 0, o donde se quedó. */
  long from;
  /** Parado tras un reinicio: al darle a reproducir sigue desde aquí (ms). */
  long resumeAt;
  /** Recuperado tras un reinicio: no empieza a contar hasta que haya alguien cerca con el mod. */
  boolean waitListeners;
  /** Última cola guardada en disco. */
  int savedRevision = -1;
  String status = "En espera";

  Speaker(UUID id, ItemDisplay display, int radius, int volume) {
    this.id = id;
    this.display = display;
    this.radius = radius;
    this.volume = volume;
  }

  Track current() {
    return list.isEmpty() ? null : list.get(Math.min(index, list.size() - 1));
  }

  /**
   * Duración de la canción actual en milisegundos: la real del audio si un jugador la ha medido, o
   * la que dicen Spotify o YouTube. El vídeo que suena puede durar unos segundos más que la ficha.
   */
  long duration() {
    Track track = current();
    if (track == null) return 0;
    return length > 0 ? length : track.seconds() * 1000L;
  }

  /** Posición en milisegundos. Mientras carga, el punto desde el que va a empezar. */
  long position(long now) {
    if (!active) return 0;
    if (loading) return from;
    return paused ? pausedAt : Math.max(0, now - anchor);
  }

  private void changed() {
    serial++;
    dirty = true;
  }

  /**
   * Empieza la canción {@code i} desde {@code offsetMs}. Siempre espera a que algún jugador la
   * tenga sonando (o al tiempo límite) para que la barra no avance antes de oírse.
   */
  void play(int i, long offsetMs, long now) {
    index = i;
    bag.remove(Integer.valueOf(i));
    active = true;
    paused = false;
    session++;
    length = 0;
    resumeAt = 0;
    waitListeners = false;
    failed.clear();
    ready.clear();
    firstReady = 0;
    readyLength = 0;
    loading = true;
    from = Math.max(0, offsetMs);
    loadingSince = now;
    anchor = now;
    status = "Cargando…";
    changed();
  }

  /** Tras un reinicio: vuelve a la canción donde se quedó, en cuanto haya alguien cerca. */
  void resume(long offsetMs, long now) {
    play(Math.clamp(index, 0, Math.max(0, list.size() - 1)), offsetMs, now);
    waitListeners = true;
  }

  void replace(List<Track> tracks, int start, long now) {
    revision++;
    list.clear();
    list.addAll(tracks);
    bag.clear();
    history.clear();
    searchingUntil = 0;
    int first = shuffle ? ThreadLocalRandom.current().nextInt(list.size()) : Math.clamp(start, 0, list.size() - 1);
    play(first, 0, now);
  }

  /**
   * Añade canciones al final de la cola, hasta {@code max}. Si el parlante no sonaba (cola vacía o
   * terminada), empieza por la primera añadida. Devuelve cuántas cupieron.
   */
  int append(List<Track> tracks, int max, long now) {
    int n = Math.min(tracks.size(), Math.max(0, max - list.size()));
    if (n == 0) return 0;
    int start = list.size();
    list.addAll(tracks.subList(0, n));
    revision++;
    searchingUntil = 0;
    // En aleatorio, las nuevas entran en la bolsa de las que faltan por sonar.
    if (shuffle && !bag.isEmpty())
      for (int k = start; k < list.size(); k++) bag.add(ThreadLocalRandom.current().nextInt(bag.size() + 1), k);
    if (!active && (start == 0 || resumeAt == 0)) play(start, 0, now);
    else dirty = true; // puede cambiar la siguiente canción
    return n;
  }

  /** Quita una canción de la cola. Si era la que sonaba, pasa a la siguiente. */
  void remove(int i, long now) {
    if (i < 0 || i >= list.size()) return;
    boolean current = i == index;
    list.remove(i);
    revision++;
    shift(bag, i);
    shift(history, i);
    if (list.isEmpty()) {
      clear();
      return;
    }
    dirty = true;
    if (i < index) index--;
    if (!current) return;
    if (!active) {
      index = Math.min(index, list.size() - 1);
      resumeAt = 0;
      status = "En espera"; // el aviso era de la canción quitada
      changed();
    } else if (shuffle && !bag.isEmpty()) play(bag.getLast(), 0, now);
    else if (index < list.size()) play(index, 0, now);
    else {
      index = list.size() - 1;
      halt("Fin de la lista");
    }
  }

  /** Quita el índice {@code removed} de una lista de posiciones y corrige las que van detrás. */
  private static void shift(Collection<Integer> positions, int removed) {
    List<Integer> kept = new ArrayList<>(positions.size());
    for (int k : positions) if (k != removed) kept.add(k > removed ? k - 1 : k);
    positions.clear();
    positions.addAll(kept);
  }

  /**
   * Un jugador ya oye la canción: su audio ha sonado en silencio y espera en pausa en el punto de
   * partida. {@code real} es lo que dura de verdad su audio, para no cortar el final.
   */
  void ready(UUID player, int session, long now, long real) {
    if (!active || !loading || session != this.session) return;
    if (ready.isEmpty()) firstReady = now;
    ready.add(player);
    if (real > 0 && readyLength == 0) readyLength = real;
    tryBegin(now);
  }

  /**
   * Arranca la canción para todos cuando ya la tienen lista todos los jugadores cercanos que no
   * fallaron, o unos segundos después del primero (los que tarden más entran por donde vaya).
   * Nunca antes de que alguien la oiga, salvo que no haya nadie cerca o pase el tope de seguridad.
   */
  void tryBegin(long now) {
    if (!active || !loading || waitListeners) return;
    boolean someone = !ready.isEmpty();
    boolean everyone = someone && listeners.stream().allMatch(id -> ready.contains(id) || failed.contains(id));
    boolean waited = someone && now - firstReady > READY_WAIT;
    boolean nobody = listeners.isEmpty() && now - loadingSince > 1500;
    if (everyone || waited || nobody || (paused && someone) || now - loadingSince > LOAD_TIMEOUT) begin(now);
  }

  /** La canción empieza a contar: los clientes que la tienen en pausa la reanudan a la vez. */
  private void begin(long now) {
    failStreak = 0;
    loading = false;
    waitListeners = false;
    // Los clientes tardan un instante en recibir el aviso y reanudar: el reloj sale con ese margen.
    anchor = now + 150 - from;
    Track track = current();
    long expected = track == null ? 0 : track.seconds() * 1000L;
    long real = readyLength;
    if (real > 0 && Math.abs(real - expected) <= Math.max(20_000, expected / 5)) length = real;
    if (paused) pausedAt = from;
    status = paused ? "En pausa" : "Reproduciendo";
    changed();
  }

  void togglePause(long now) {
    if (!active) return;
    if (loading) {
      paused = !paused;
      status = paused ? "En pausa" : "Cargando…";
      changed();
      tryBegin(now);
      return;
    }
    if (paused) {
      anchor = now - pausedAt;
      paused = false;
      status = "Reproduciendo";
    } else {
      pausedAt = Math.max(0, position(now));
      paused = true;
      status = "En pausa";
    }
    changed();
  }

  void seek(long ms, long now) {
    if (!active) {
      play(index, ms, now);
      return;
    }
    // Aún cargando: solo cambia desde dónde empezará; el reloj sigue parado hasta que suene.
    if (loading) {
      from = Math.max(0, ms);
      changed();
      return;
    }
    if (paused) pausedAt = ms;
    else anchor = now - ms;
    changed();
  }

  /**
   * Un oyente no consigue reproducir la canción. Devuelve true si ya ninguno cercano puede y se
   * pasó a la siguiente (o se paró tras varias seguidas).
   */
  boolean failed(UUID player, int session, long now) {
    if (!active || session != this.session || !listeners.contains(player)) return false;
    failed.add(player);
    if (!failed.containsAll(listeners)) {
      tryBegin(now);
      return false;
    }
    boolean last = list.size() == 1 || (!shuffle && index + 1 >= list.size());
    if (++failStreak >= 5 || last) {
      failStreak = 0;
      halt("No se pudo reproducir");
    } else next(true, now);
    return true;
  }

  void halt(String status) {
    active = false;
    paused = false;
    loading = false;
    this.status = status;
    changed();
  }

  void clear() {
    revision++;
    list.clear();
    bag.clear();
    history.clear();
    index = 0;
    halt("En espera");
  }

  void remember() {
    if (history.size() >= 100) history.removeLast();
    history.push(index);
  }

  void next(boolean auto, long now) {
    if (list.isEmpty()) return;
    int next = index + 1;
    if (shuffle && list.size() > 1) {
      if (bag.isEmpty()) {
        for (int i = 0; i < list.size(); i++) if (i != index) bag.add(i);
        Collections.shuffle(bag);
      }
      next = bag.removeLast();
    } else if (next >= list.size()) {
      if (auto) {
        halt("Fin de la lista");
        return;
      }
      next = 0;
    }
    remember();
    play(next, 0, now);
  }

  void previous(long now) {
    if (list.isEmpty()) return;
    // Como en cualquier reproductor: tras unos segundos, vuelve al inicio de la canción.
    if (active && position(now) > 5000) {
      seek(0, now);
      return;
    }
    play(history.isEmpty() ? Math.max(0, index - 1) : history.pop(), 0, now);
  }

  /** Avanza solo cuando la canción ha terminado según su duración. */
  void update(long now) {
    // Recuperado tras un reinicio: espera a que llegue alguien en vez de sonar para nadie.
    if (active && loading && waitListeners) {
      if (listeners.isEmpty()) loadingSince = now;
      else waitListeners = false;
    }
    tryBegin(now);
    Track track = current();
    if (active && !paused && track != null && position(now) >= duration() + 800)
      next(true, now);
  }
}
