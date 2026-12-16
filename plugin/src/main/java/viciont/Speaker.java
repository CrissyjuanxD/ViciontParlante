package viciont;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.entity.ItemDisplay;

/**
 * Estado compartido de un parlante. El servidor no toca audio: lleva una línea de tiempo con el
 * reloj del sistema y los clientes reproducen la canción en el segundo que les indica.
 */
final class Speaker {
  /** Margen antes de cada canción para que los clientes tengan tiempo de cargarla. */
  static final long PREROLL = 1500;

  final UUID id;
  final ItemDisplay display;
  final List<Track> list = new ArrayList<>();
  final List<Integer> bag = new ArrayList<>();
  final Deque<Integer> history = new ArrayDeque<>();
  /** Jugadores que reciben la sincronización de este parlante. */
  final Set<UUID> listeners = new HashSet<>();

  int radius, volume, index, serial;
  boolean shuffle, paused, active, dirty;
  long anchor, pausedAt, idle, nextAction, searchingUntil;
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

  /** Posición en milisegundos. Es negativa durante el margen inicial. */
  long position(long now) {
    if (!active) return 0;
    return paused ? pausedAt : now - anchor;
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
    anchor = offsetMs > 0 ? now - offsetMs : now + PREROLL;
    status = "Reproduciendo";
    changed();
  }

  void replace(List<Track> tracks, long now) {
    list.clear();
    list.addAll(tracks);
    bag.clear();
    history.clear();
    searchingUntil = 0;
    play(shuffle ? ThreadLocalRandom.current().nextInt(list.size()) : 0, 0, now);
  }

  void togglePause(long now) {
    if (!active) return;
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
    if (paused) pausedAt = ms;
    else anchor = now - ms;
    changed();
  }

  void halt(String status) {
    active = false;
    paused = false;
    this.status = status;
    changed();
  }

  void clear() {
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
    Track track = current();
    if (active && !paused && track != null && position(now) >= track.seconds() * 1000L + 500)
      next(true, now);
  }
}
