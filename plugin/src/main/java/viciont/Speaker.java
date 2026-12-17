package viciont;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.entity.ItemDisplay;

/**
 * Estado compartido de un parlante. El servidor no toca audio: lleva una línea de tiempo con el
 * reloj del sistema y los clientes reproducen la canción en el segundo que les indica.
 */
final class Speaker {
  /** Si ningún cliente avisa de que tiene la canción cargada, empieza igualmente tras este tiempo. */
  static final long LOAD_TIMEOUT = 30_000;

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
  /** Canciones seguidas que nadie pudo reproducir: a la quinta se para, para no recorrer toda la cola. */
  int failStreak;

  int radius, volume, index, serial, session;
  /** La canción está parada en 0 hasta que algún cliente la tiene cargada. */
  boolean shuffle, paused, active, dirty, loading;
  long anchor, pausedAt, idle, nextAction, searchingUntil, loadingSince;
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

  /** Posición en milisegundos. */
  long position(long now) {
    if (!active || loading) return 0;
    return paused ? pausedAt : Math.max(0, now - anchor);
  }

  private void changed() {
    serial++;
    dirty = true;
  }

  void play(int i, long offsetMs, long now) {
    index = i;
    bag.remove(Integer.valueOf(i));
    active = true;
    paused = false;
    session++;
    failed.clear();
    loading = offsetMs <= 0;
    loadingSince = now;
    anchor = now - Math.max(0, offsetMs);
    status = loading ? "Cargando…" : "Reproduciendo";
    changed();
  }

  void replace(List<Track> tracks, long now) {
    revision++;
    list.clear();
    list.addAll(tracks);
    bag.clear();
    history.clear();
    searchingUntil = 0;
    play(shuffle ? ThreadLocalRandom.current().nextInt(list.size()) : 0, 0, now);
  }

  /** Un cliente ya tiene la canción lista: empieza para todos desde el principio. */
  void ready(int session, long now) {
    if (!active || !loading || session != this.session) return;
    failStreak = 0;
    loading = false;
    anchor = now + 250; // margen para que el aviso llegue a todos los clientes a la vez
    if (paused) pausedAt = 0;
    status = paused ? "En pausa" : "Reproduciendo";
    changed();
  }

  void togglePause(long now) {
    if (!active) return;
    if (loading) {
      paused = !paused;
      status = paused ? "En pausa" : "Cargando…";
      changed();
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
    loading = false;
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
    if (!failed.containsAll(listeners)) return false;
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
    // Nadie con el mod cerca, o nadie lo consigue cargar: la canción empieza igualmente.
    if (active && loading
        && (now - loadingSince > LOAD_TIMEOUT || (listeners.isEmpty() && now - loadingSince > 1500)))
      ready(session, now);
    Track track = current();
    if (active && !paused && track != null && position(now) >= track.seconds() * 1000L + 500)
      next(true, now);
  }
}
