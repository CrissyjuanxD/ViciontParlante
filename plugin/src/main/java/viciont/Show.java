package viciont;

import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Supplier;
import org.bukkit.entity.Player;

/**
 * La canción de un efecto de ViciontEffects. No sale de ningún parlante: la oyen todos los que ven
 * el efecto, igual de fuerte. Como en un parlante, cada mod la reproduce en su PC y aquí solo se
 * lleva el reloj para que vayan a la vez.
 */
final class Show {
  /** Cuando un jugador ya la tiene lista, se espera a los demás como mucho esto. */
  private static final long READY_WAIT = 5_000;
  /** Si nadie contesta en este tiempo, el efecto sale igual y la canción entra cuando cargue. */
  private static final long LOAD_TIMEOUT = 45_000;
  /** Si no hay nadie que la pueda oír, el efecto no se queda esperando. */
  private static final long NOBODY_WAIT = 1_500;

  final UUID id = UUID.randomUUID();
  final Supplier<? extends Collection<? extends Player>> audience;
  /** Jugadores que reciben su sincronización. */
  final Set<UUID> listeners = new HashSet<>();
  private final Set<UUID> ready = new HashSet<>(), failed = new HashSet<>();
  private final Track track;
  private final String link;
  private final int volume;
  private final long created = System.currentTimeMillis();
  private long from, anchor, firstReady, length;
  private boolean started, stopped;
  /** Se quita de golpe en vez de bajar el volumen. */
  boolean cut;
  boolean dirty = true;
  String failure;

  Show(
      Track track,
      String link,
      double second,
      double volume,
      Supplier<? extends Collection<? extends Player>> audience) {
    this.track = track;
    this.link = link;
    this.volume = (int) Math.round(Math.clamp(volume, 0, 1) * 100);
    this.audience = audience;
    from = Math.max(0, Math.round(second * 1000));
  }

  /** Ya la tienen lista los que la van a oír, o no hay que esperar más. */
  boolean isReady() {
    long now = System.currentTimeMillis();
    if (ready.isEmpty()) return now - created > (listeners.isEmpty() ? NOBODY_WAIT : LOAD_TIMEOUT);
    return now - firstReady > READY_WAIT
        || listeners.stream().allMatch(p -> ready.contains(p) || failed.contains(p));
  }

  void ready(UUID player, long real) {
    if (started || !listeners.contains(player)) return;
    if (ready.isEmpty()) firstReady = System.currentTimeMillis();
    ready.add(player);
    if (real > 0 && length == 0) length = real;
  }

  /** Ese jugador no la puede poner. Si ya empezó, su mod lo vuelve a intentar solo. */
  void failed(UUID player, String reason) {
    if (started || !listeners.contains(player)) return;
    failed.add(player);
    if (failed.containsAll(listeners)) failure = reason;
  }

  void forget(UUID player) {
    listeners.remove(player);
    ready.remove(player);
    failed.remove(player);
  }

  void start(double second) {
    from = Math.max(0, Math.round(second * 1000));
    anchor = System.currentTimeMillis() - from;
    started = true;
    dirty = true;
  }

  void stop(boolean now) {
    stopped = true;
    cut = now;
  }

  long position(long now) {
    return started ? Math.max(0, now - anchor) : from;
  }

  boolean over(long now) {
    return stopped || failure != null || (started && length > 0 && position(now) > length + 800);
  }

  boolean sounding() {
    return started && !over(System.currentTimeMillis());
  }

  String title() {
    return track.title().isEmpty() ? link : track.title();
  }

  /** El mismo aviso que el de un parlante, con el enlace: así el mod sabe que no baja con la distancia. */
  byte[] message(long now) {
    JsonObject o = new JsonObject();
    o.addProperty("sp", id.toString());
    o.addProperty("e", link);
    o.addProperty("x", 0);
    o.addProperty("y", 0);
    o.addProperty("z", 0);
    o.addProperty("r", 3);
    o.addProperty("v", volume);
    o.addProperty("n", 1);
    o.addProperty("q", 1);
    o.addProperty("w", !started);
    o.addProperty("t", position(now));
    o.addProperty("p", false);
    if (length > 0) o.addProperty("len", length);
    track.write(o, "");
    return ("\5" + o).getBytes(StandardCharsets.UTF_8);
  }
}
