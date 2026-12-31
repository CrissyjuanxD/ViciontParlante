package viciont;

import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.player.*;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.EntitiesUnloadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Coordina los parlantes y las canciones de los efectos de ViciontEffects. Cada cliente con el mod descarga y reproduce el audio por su cuenta
 * desde su propia conexión: YouTube exige iniciar sesión a casi cualquier IP de hosting, así que
 * el servidor solo reparte la cola, el segundo exacto, el volumen y el radio.
 */
public final class Parlante extends JavaPlugin implements Listener {
  static final String CHANNEL = "viciontparlante:player";
  static final int PROTOCOL = 6;
  static final String MOD = "ViciontParlante-Fabric-2.6.0.jar";

  /** Cada plugin guarda sus muebles con su propio nombre. */
  private static final String[] FURNITURE = {"viciont", "quasoplugin"};

  private final Map<UUID, Speaker> speakers = new HashMap<>();
  /** Las canciones de los efectos que están puestos. */
  private final Map<UUID, Show> shows = new LinkedHashMap<>();
  /** Jugadores con un mod que sabe poner la canción de un efecto (2.6.0 o más nuevo). */
  private final Set<UUID> effects = new HashSet<>();
  /** El efecto de las luces, o vacío si no hay. */
  private String lights = "";
  private boolean defaultLit, connected;
  private final Map<UUID, View> views = new HashMap<>();
  private final Map<UUID, Integer> clients = new HashMap<>();
  private final Map<UUID, Upload> uploads = new HashMap<>();
  private final Map<UUID, Long> nextUpload = new HashMap<>();
  private static final int MAX_QUEUE = 500;
  private int maxRadius, limit, defaultRadius, defaultVolume;
  private long tick;
  /** Estado de cada parlante (volumen, radio, canción, segundo) guardado en el propio mueble. */
  private NamespacedKey stateKey;
  /** Las colas, comprimidas, en plugins/ViciontParlante/parlantes/<id>.json.gz. */
  private File queues;
  /** Un solo hilo escribe en disco, en orden, sin parar el servidor. */
  private ExecutorService disk;

  private static final class View {
    final Speaker s;
    int revision = -1;
    long last = -1;

    View(Speaker s) {
      this.s = s;
    }
  }

  private static final class Upload {
    final Speaker s;
    /** Se añaden al final de la cola en vez de sustituirla. */
    final boolean append;
    final List<Track> tracks = new ArrayList<>();
    int parts;

    Upload(Speaker s, boolean append) {
      this.s = s;
      this.append = append;
    }
  }

  @Override
  public void onEnable() {
    saveDefaultConfig();
    loadSettings();
    stateKey = new NamespacedKey(this, "estado");
    queues = new File(getDataFolder(), "parlantes");
    queues.mkdirs();
    disk = Executors.newSingleThreadExecutor(r -> {
      Thread t = new Thread(r, "ViciontParlante-guardado");
      t.setDaemon(true);
      return t;
    });
    forgetOldQueues();
    var command = getCommand("viciontparlante");
    command.setExecutor((sender, cmd, label, args) -> {
      admin(sender, label, args);
      return true;
    });
    command.setTabCompleter((sender, cmd, label, args) -> {
      if (args.length != 1) return List.of();
      return SUBCOMMANDS.stream().filter(s -> s.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
    });
    Bukkit.getPluginManager().registerEvents(this, this);
    Bukkit.getMessenger().registerOutgoingPluginChannel(this, CHANNEL);
    Bukkit.getMessenger()
        .registerIncomingPluginChannel(
            this,
            CHANNEL,
            (channel, p, data) -> {
              if (data.length > 32767) return;
              String text = new String(data, StandardCharsets.UTF_8);
              if (Bukkit.isPrimaryThread()) command(p, text);
              else Bukkit.getScheduler().runTask(this, () -> command(p, text));
            });
    Bukkit.getScheduler().runTaskTimer(this, this::update, 1, 1);
    // Tras un reinicio (o /reload), los parlantes que sonaban vuelven a sonar donde se quedaron.
    for (World w : Bukkit.getWorlds())
      for (ItemDisplay d : w.getEntitiesByClass(ItemDisplay.class)) restore(d);
    getLogger().info("Reproducción en el cliente activa (protocolo " + PROTOCOL + ").");
  }

  @Override
  public void onDisable() {
    // Aquí Paper ya no deja mandar mensajes a los clientes: solo se guarda cada parlante. Al
    // cerrar el servidor los jugadores se desconectan y su cliente para el audio por sí solo.
    long now = System.currentTimeMillis();
    if (connected && Bukkit.getPluginManager().isPluginEnabled("ViciontEffects")) RadioEfectos.quitar();
    shows.clear();
    for (Speaker s : speakers.values()) {
      shine(s, false);
      try {
        save(s, now);
      } catch (RuntimeException e) {
        getLogger().warning("No se pudo guardar un parlante: " + e);
      }
    }
    disk.shutdown();
    try {
      if (!disk.awaitTermination(10, TimeUnit.SECONDS)) getLogger().warning("No se terminaron de guardar las colas.");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    speakers.clear();
    views.clear();
  }

  private static final List<String> SUBCOMMANDS = List.of("ayuda", "estado", "reload", "detener");

  /** Lee config.yml. Al recargar, los parlantes que ya existen se ajustan al nuevo radio máximo. */
  private void loadSettings() {
    maxRadius = Math.clamp(getConfig().getInt("radio-maximo", 48), 3, 96);
    limit = Math.clamp(getConfig().getInt("max-parlantes", 4), 1, 16);
    defaultRadius = Math.clamp(getConfig().getInt("radio", 15), 3, maxRadius);
    defaultVolume = Math.clamp(getConfig().getInt("volumen", 75), 0, 100);
    for (Speaker s : speakers.values()) {
      if (s.radius > maxRadius) {
        s.radius = maxRadius;
        s.dirty = true;
      }
    }
    loadLights();
  }

  /** Con ViciontEffects puesto: las luces del parlante y las canciones de los efectos. */
  private void loadLights() {
    for (Speaker s : speakers.values()) shine(s, false);
    lights = "";
    defaultLit = getConfig().getBoolean("luces-encendidas", false);
    if (!Bukkit.getPluginManager().isPluginEnabled("ViciontEffects")) return;
    String effect = getConfig().getString("luces", "conciertos/disco");
    try {
      if (!connected) {
        connected = RadioEfectos.conectar(this);
        if (!connected) getLogger().warning("Actualiza ViciontEffects a la 1.2.0 para que sus efectos puedan llevar canciones con enlace.");
      }
      if (effect.isBlank()) return;
      if (Luces.preparar(this, effect)) lights = effect;
      else getLogger().warning("El efecto " + effect + " no está en ViciontEffects: los parlantes van sin luces.");
    } catch (RuntimeException | LinkageError e) {
      getLogger().warning("No se pudo conectar con ViciontEffects: " + e);
    }
  }

  /** Enciende o apaga las luces de un parlante. Si alguien las quitó desde ViciontEffects, se quedan apagadas. */
  private void shine(Speaker s, boolean on) {
    if (s.shining == null && (!on || lights.isEmpty())) return;
    try {
      if (s.shining != null && !s.shining.encendidas()) {
        s.shining = null;
        s.lit = false;
      } else if (on && s.shining == null) {
        s.shining = Luces.encender(lights, floor(s));
        if (s.shining == null) s.lit = false;
      } else if (!on) {
        s.shining.apagar();
        s.shining = null;
      }
    } catch (RuntimeException | LinkageError e) {
      s.shining = null;
      s.lit = false;
      getLogger().warning("Fallaron las luces de ViciontEffects: " + e);
    }
  }

  /** El suelo del parlante: el modelo flota a media altura, pero la parte que se pulsa empieza abajo. */
  private static Location floor(Speaker s) {
    Location place = s.display.getLocation();
    String id = s.id.toString();
    for (Entity part : place.getWorld().getNearbyEntities(place, 3, 3, 3))
      if (part instanceof Interaction && id.equals(tag(part, "mueble_parte")) && part.getLocation().getY() < place.getY())
        place = part.getLocation();
    return place;
  }

  void add(Show show) {
    shows.put(show.id, show);
  }

  /** La quita y avisa a quienes la oían. */
  void remove(Show show) {
    if (shows.remove(show.id) != null && isEnabled()) sync(show, System.currentTimeMillis());
  }

  /** /viciontparlante <ayuda|estado|reload|detener> */
  private void admin(org.bukkit.command.CommandSender sender, String label, String[] args) {
    String sub = args.length == 0 ? "ayuda" : args[0].toLowerCase(Locale.ROOT);
    switch (sub) {
      case "estado" -> status(sender);
      case "reload", "recargar" -> {
        saveDefaultConfig();
        reloadConfig();
        loadSettings();
        for (Speaker s : speakers.values()) refresh(s);
        sender.sendMessage("§dViciontParlante §7· config.yml recargado: radio " + defaultRadius
            + " (máx. " + maxRadius + "), volumen " + defaultVolume + "%, máximo "
            + limit + " parlantes activos.");
      }
      case "detener", "stop" -> {
        long now = System.currentTimeMillis();
        int stopped = 0;
        for (Speaker s : speakers.values()) {
          if (!s.active) continue;
          s.halt("En espera");
          sync(s, now);
          refresh(s);
          stopped++;
        }
        sender.sendMessage("§dViciontParlante §7· parlantes detenidos: §f" + stopped);
      }
      default -> {
        sender.sendMessage("§dViciontParlante " + getPluginMeta().getVersion() + " §7· comandos:");
        sender.sendMessage("§f/" + label + " estado §7· jugadores con el mod y parlantes activos");
        sender.sendMessage("§f/" + label + " reload §7· vuelve a leer config.yml sin reiniciar");
        sender.sendMessage("§f/" + label + " detener §7· para todos los parlantes que suenan");
      }
    }
  }

  private void status(org.bukkit.command.CommandSender sender) {
    long now = System.currentTimeMillis();
    long modded = Bukkit.getOnlinePlayers().stream()
        .filter(p -> Objects.equals(clients.get(p.getUniqueId()), PROTOCOL))
        .count();
    sender.sendMessage("§dViciontParlante " + getPluginMeta().getVersion()
        + " §7· el audio se reproduce en cada cliente (protocolo " + PROTOCOL + ")");
    sender.sendMessage("§7Jugadores con el mod: §f" + modded + " / " + Bukkit.getOnlinePlayers().size());
    sender.sendMessage("§7Parlantes activos: §f" + activeCount() + " / " + limit);
    for (Speaker s : speakers.values()) {
      Track t = s.current();
      if (!s.active || t == null) continue;
      sender.sendMessage("§8- §f" + t.title() + " §7· " + s.status + " · "
          + Math.max(0, s.position(now) / 1000) + "/" + s.duration() / 1000 + " s · "
          + s.listeners.size() + " oyentes · radio " + s.radius);
    }
    if (shows.isEmpty()) return;
    sender.sendMessage("§7Canciones de efectos: §f" + shows.size());
    for (Show s : shows.values())
      sender.sendMessage("§8- §f" + s.title() + " §7· " + (s.sounding() ? "Reproduciendo · " + s.position(now) / 1000 + " s" : "Cargando…")
          + " · " + s.listeners.size() + " oyentes");
  }

  static String tag(Entity entity, String key) {
    var data = entity.getPersistentDataContainer();
    for (String plugin : FURNITURE) {
      String value = data.get(new NamespacedKey(plugin, key), PersistentDataType.STRING);
      if (value != null) return value;
    }
    return null;
  }

  private boolean valid(Speaker s, Player p) {
    return s.display.isValid()
        && s.display.getWorld() == p.getWorld()
        && p.getLocation().distanceSquared(s.display.getLocation()) <= 36;
  }

  private boolean modded(UUID id) {
    return Objects.equals(clients.get(id), PROTOCOL);
  }

  private long activeCount() {
    return speakers.values().stream().filter(s -> s.active).count();
  }

  @EventHandler(priority = EventPriority.HIGHEST)
  public void right(PlayerInteractEntityEvent e) {
    Player p = e.getPlayer();
    if (p.isSneaking()
        || e.getHand() != EquipmentSlot.HAND
        || !(e.getRightClicked() instanceof Interaction hit)) return;
    String key = tag(hit, "mueble_parte");
    if (key == null) return;
    UUID id;
    try {
      id = UUID.fromString(key);
    } catch (IllegalArgumentException ex) {
      return;
    }
    if (!(Bukkit.getEntity(id) instanceof ItemDisplay d) || !"parlante".equals(tag(d, "mueble")))
      return;
    e.setCancelled(true);
    if (clients.get(p.getUniqueId()) == null) {
      // Puede que su mod aún no haya saludado (acaba de entrar): se le pregunta y se reintenta.
      ask(p);
      Bukkit.getScheduler().runTaskLater(this, () -> open(p, id, d), 12);
      return;
    }
    open(p, id, d);
  }

  private void open(Player p, UUID id, ItemDisplay d) {
    if (!p.isOnline() || !d.isValid()) return;
    Integer version = clients.get(p.getUniqueId());
    if (version == null) {
      p.sendMessage("§dInstala " + MOD + " (Fabric) en tu cliente para usar el parlante.");
      return;
    }
    if (version != PROTOCOL) {
      p.sendMessage("§dActualiza tu mod a " + MOD + " para usar este parlante.");
      return;
    }
    Speaker s = speaker(d);
    if (!valid(s, p)) return;
    View view = new View(s);
    views.put(p.getUniqueId(), view);
    send(p, view, true);
  }

  /** Pide al mod del jugador que salude. Si no tiene el mod, el mensaje se ignora. */
  private void ask(Player p) {
    if (p.isOnline()) p.sendPluginMessage(this, CHANNEL, new byte[] {7});
  }

  @EventHandler
  public void join(PlayerJoinEvent e) {
    Player p = e.getPlayer();
    // El cliente registra el canal unos instantes después de entrar: se pregunta varias veces.
    for (long delay : new long[] {20, 60, 160})
      Bukkit.getScheduler().runTaskLater(this, () -> {
        if (p.isOnline() && !modded(p.getUniqueId())) ask(p);
      }, delay);
  }

  @EventHandler
  public void quit(PlayerQuitEvent e) {
    UUID id = e.getPlayer().getUniqueId();
    // Al reconectar muy rápido, la salida de la sesión vieja puede llegar después de la nueva.
    Player current = Bukkit.getPlayer(id);
    if (current != null && current != e.getPlayer()) return;
    clients.remove(id);
    views.remove(id);
    uploads.remove(id);
    nextUpload.remove(id);
    effects.remove(id);
    speakers.values().forEach(s -> s.listeners.remove(id));
    shows.values().forEach(s -> s.forget(id));
  }

  private void command(Player p, String command) {
    if (!p.isOnline()) return;
    UUID id = p.getUniqueId();
    String[] parts = command.split(" ", 2);
    String name = parts[0];
    String arg = parts.length == 2 ? parts[1] : "";
    if (name.equals("hello")) {
      int version = 1;
      try {
        version = arg.isEmpty() ? 1 : Integer.parseInt(arg.strip());
      } catch (NumberFormatException ignored) {
      }
      Integer before = clients.put(id, version);
      if (version != PROTOCOL) {
        if (before == null) p.sendMessage("§dTu mod ViciontParlante es de otra versión. Usa " + MOD + ".");
        return;
      }
      p.sendPluginMessage(this, CHANNEL, new byte[] {8});
      // Si entra donde ya suena un parlante, recibe la canción por donde va sin esperar.
      for (Speaker s : speakers.values())
        if (s.active && s.display.isValid() && s.display.getWorld() == p.getWorld()) s.dirty = true;
      return;
    }
    if (!modded(id)) return;
    if (name.equals("effects")) {
      effects.add(id);
      shows.values().forEach(s -> s.dirty = true);
      return;
    }
    if (name.equals("ready")) {
      ready(p, arg);
      return;
    }
    if (name.equals("fail")) {
      fail(p, arg);
      return;
    }
    if (name.startsWith("q")) {
      upload(p, name, arg);
      return;
    }
    View v = views.get(id);
    if (v == null) return;
    Speaker s = v.s;
    if (name.equals("close") || !valid(s, p)) {
      views.remove(id);
      return;
    }
    if (v.last == tick) return;
    v.last = tick;
    int n = 0;
    if (!arg.isEmpty()) {
      try {
        n = Integer.parseInt(arg);
      } catch (NumberFormatException ex) {
        return;
      }
    }
    long now = System.currentTimeMillis();
    switch (name) {
      case "radius" -> {
        s.radius = Math.clamp(n, 3, maxRadius);
        s.dirty = true;
      }
      case "volume" -> {
        s.volume = Math.clamp(n, 0, 100);
        s.dirty = true;
      }
      case "shuffle" -> {
        s.shuffle = !s.shuffle;
        s.bag.clear();
      }
      case "lights" -> s.lit = !lights.isEmpty() && !s.lit;
      case "searching" -> s.searchingUntil = tick + 600;
      case "searchfail" -> s.searchingUntil = 0;
      case "stop" -> s.clear();
      case "remove" -> {
        if (n < 0 || n >= s.list.size()) return;
        s.remove(n, now);
      }
      case "pause" -> {
        if (s.active) s.togglePause(now);
        else if (!s.list.isEmpty() && canStart(s, p)) s.play(s.index, s.resumeAt, now);
      }
      case "next", "prev", "pick", "seek" -> {
        if (s.list.isEmpty() || !canStart(s, p)) return;
        switch (name) {
          case "next" -> s.next(false, now);
          case "prev" -> s.previous(now);
          case "pick" -> {
            if (n < 0 || n >= s.list.size()) return;
            s.remember();
            s.play(n, 0, now);
          }
          default -> s.seek(Math.clamp(n, 0, Math.max(0, s.duration() / 1000 - 1)) * 1000L, now);
        }
      }
      default -> {
        return;
      }
    }
    if (s.dirty) sync(s, now);
    refresh(s);
  }

  /**
   * La cola llega en partes: «qbegin <parlante> [add]», varios qadd con hasta 25 canciones y
   * «qend [canción por la que empezar]». Con add se añaden al final en vez de sustituir la cola.
   */
  private void upload(Player p, String name, String arg) {
    UUID id = p.getUniqueId();
    switch (name) {
      case "qbegin" -> {
        uploads.remove(id);
        String[] words = arg.strip().split(" ");
        Speaker s;
        try {
          s = speakers.get(UUID.fromString(words[0]));
        } catch (IllegalArgumentException e) {
          return;
        }
        if (s == null || !valid(s, p)) return;
        if (tick < nextUpload.getOrDefault(id, 0L)) {
          p.sendMessage("§cEspera un momento antes de cargar otro enlace.");
          return;
        }
        nextUpload.put(id, tick + 30);
        uploads.put(id, new Upload(s, words.length > 1 && words[1].equals("add")));
      }
      case "qadd" -> {
        Upload u = uploads.get(id);
        if (u == null) return;
        JsonArray array;
        try {
          array = JsonParser.parseString(arg).getAsJsonArray();
        } catch (RuntimeException e) {
          uploads.remove(id);
          return;
        }
        if (++u.parts > 30) {
          uploads.remove(id);
          return;
        }
        for (JsonElement element : array) {
          if (u.tracks.size() >= MAX_QUEUE) break;
          Track t = Track.parse(element);
          if (t != null) u.tracks.add(t);
        }
      }
      case "qend" -> {
        Upload u = uploads.remove(id);
        if (u == null || u.tracks.isEmpty()) return;
        Speaker s = u.s;
        if (speakers.get(s.id) != s || !valid(s, p)) return;
        boolean starts = !u.append || (!s.active && (s.list.isEmpty() || s.resumeAt == 0));
        if (starts && !s.active && activeCount() >= limit) {
          s.searchingUntil = 0;
          p.sendMessage("§cHay demasiados parlantes activos.");
          return;
        }
        long now = System.currentTimeMillis();
        if (u.append) {
          int added = s.append(u.tracks, MAX_QUEUE, now);
          if (added < u.tracks.size())
            p.sendMessage("§dLa cola está llena (" + MAX_QUEUE + " canciones): se añadieron " + added + ".");
        } else {
          int start = 0;
          try {
            start = arg.isBlank() ? 0 : Integer.parseInt(arg.strip());
          } catch (NumberFormatException ignored) {
          }
          s.replace(u.tracks, start, now);
        }
        sync(s, now);
        refresh(s);
      }
      default -> {}
    }
  }

  /**
   * «ready <parlante> <sesión> <ms sonando> <duración real ms>»: ese jugador ya oye la canción (en
   * silencio y en pausa en el punto de partida). Empieza cuando la tienen todos los cercanos.
   */
  private void ready(Player p, String arg) {
    String[] parts = arg.split(" ");
    if (parts.length != 4) return;
    try {
      Show show = shows.get(UUID.fromString(parts[0]));
      if (show != null) {
        show.ready(p.getUniqueId(), Long.parseLong(parts[3]));
        return;
      }
      Speaker s = speakers.get(UUID.fromString(parts[0]));
      if (s == null || !s.listeners.contains(p.getUniqueId())) return;
      long now = System.currentTimeMillis();
      s.ready(p.getUniqueId(), Integer.parseInt(parts[1]), now, Long.parseLong(parts[3]));
      if (s.dirty) {
        sync(s, now);
        refresh(s);
      }
    } catch (IllegalArgumentException ignored) {
    }
  }

  /**
   * «fail <parlante> <sesión>»: ese jugador no puede reproducir la canción; si nadie puede, se salta.
   * En la canción de un efecto va detrás el motivo, para quien lo lanzó.
   */
  private void fail(Player p, String arg) {
    String[] parts = arg.split(" ", 3);
    if (parts.length < 2) return;
    try {
      Show show = shows.get(UUID.fromString(parts[0]));
      if (show != null) {
        show.failed(p.getUniqueId(), parts.length > 2 ? Track.clean(parts[2], 60) : "no se pudo reproducir");
        return;
      }
      Speaker s = speakers.get(UUID.fromString(parts[0]));
      if (s == null) return;
      Track song = s.current();
      long now = System.currentTimeMillis();
      if (!s.failed(p.getUniqueId(), Integer.parseInt(parts[1]), now)) return;
      Component note =
          Component.text("No se pudo reproducir «" + (song == null ? "?" : song.title()) + "»"
              + (s.active ? ", pasando a la siguiente" : ""), TextColor.color(0xffa8a8));
      for (UUID id : s.listeners) {
        Player l = Bukkit.getPlayer(id);
        if (l != null) l.sendActionBar(note);
      }
      sync(s, now);
      refresh(s);
    } catch (IllegalArgumentException ignored) {
    }
  }

  private boolean canStart(Speaker s, Player p) {
    if (tick < s.nextAction) return false;
    if (!s.active && activeCount() >= limit) {
      p.sendMessage("§cHay demasiados parlantes activos.");
      return false;
    }
    s.nextAction = tick + 10;
    return true;
  }

  private void update() {
    tick++;
    long now = System.currentTimeMillis();
    for (var it = views.entrySet().iterator(); it.hasNext(); ) {
      var entry = it.next();
      Player p = Bukkit.getPlayer(entry.getKey());
      if (p == null || !valid(entry.getValue().s, p)) {
        if (p != null) p.sendPluginMessage(this, CHANNEL, new byte[] {4});
        it.remove();
      } else if (tick % 10 == 0) send(p, entry.getValue(), false);
    }
    for (var it = speakers.values().iterator(); it.hasNext(); ) {
      Speaker s = it.next();
      if (!s.display.isValid() || s.idle > 12000) {
        if (s.display.isValid()) save(s, now);
        shine(s, false);
        s.halt("En espera");
        sync(s, now);
        it.remove();
        continue;
      }
      if (tick % 100 == 0) save(s, now);
      if (tick % 20 == 0) {
        boolean watched = views.values().stream().anyMatch(v -> v.s == s);
        s.idle = watched || (s.active && !s.paused) ? 0 : s.idle + 20;
      }
      s.update(now);
      // Las luces duran lo que la música: se apagan en pausa y siguen encendidas al cambiar de canción.
      shine(s, s.lit && s.active && !s.paused && (!s.loading || s.shining != null));
      if (s.dirty || tick % 20 == 0) sync(s, now);
    }
    for (var it = shows.values().iterator(); it.hasNext(); ) {
      Show s = it.next();
      boolean over = s.over(now);
      if (over || s.dirty || tick % 20 == 0) sync(s, now);
      if (over) it.remove();
    }
  }

  /** Igual que con un parlante, pero para quienes ven el efecto, estén donde estén. */
  private void sync(Show s, long now) {
    s.dirty = false;
    Set<UUID> near = new HashSet<>();
    if (!s.over(now)) {
      byte[] data = null;
      for (Player p : s.audience.get()) {
        UUID id = p.getUniqueId();
        if (!modded(id) || !effects.contains(id)) continue;
        if (data == null) data = s.message(now);
        p.sendPluginMessage(this, CHANNEL, data);
        near.add(id);
      }
    }
    // 6, de golpe; 9, bajando el volumen
    byte[] stop = ((char) (s.cut ? 6 : 9) + s.id.toString()).getBytes(StandardCharsets.UTF_8);
    for (UUID id : s.listeners) {
      Player p = Bukkit.getPlayer(id);
      if (p != null && !near.contains(id)) p.sendPluginMessage(this, CHANNEL, stop);
    }
    s.listeners.clear();
    s.listeners.addAll(near);
  }

  /** Envía el estado de reproducción a los clientes cercanos y avisa a los que ya no lo están. */
  private void sync(Speaker s, long now) {
    s.dirty = false;
    Set<UUID> near = new HashSet<>();
    Track track = s.current();
    if (s.active && track != null && s.display.isValid()) {
      Location pos = s.display.getLocation();
      double reach = s.radius + 16;
      byte[] data = null;
      for (Player p : pos.getWorld().getNearbyPlayers(pos, reach)) {
        if (!modded(p.getUniqueId()) || p.getLocation().distanceSquared(pos) > reach * reach)
          continue;
        if (data == null) data = syncMessage(s, track, pos, now);
        p.sendPluginMessage(this, CHANNEL, data);
        near.add(p.getUniqueId());
      }
    }
    byte[] stop = ("\6" + s.id).getBytes(StandardCharsets.UTF_8);
    for (UUID id : s.listeners) {
      Player p = Bukkit.getPlayer(id);
      if (p != null && !near.contains(id)) p.sendPluginMessage(this, CHANNEL, stop);
    }
    s.listeners.clear();
    s.listeners.addAll(near);
  }

  private byte[] syncMessage(Speaker s, Track track, Location pos, long now) {
    JsonObject o = new JsonObject();
    o.addProperty("sp", s.id.toString());
    o.addProperty("x", pos.getX());
    o.addProperty("y", pos.getY());
    o.addProperty("z", pos.getZ());
    o.addProperty("r", s.radius);
    o.addProperty("v", s.volume);
    o.addProperty("n", s.serial);
    o.addProperty("q", s.session);
    o.addProperty("w", s.loading);
    o.addProperty("t", s.position(now));
    o.addProperty("p", s.paused);
    if (s.length > 0) o.addProperty("len", s.length);
    track.write(o, "");
    Track next = null;
    if (s.shuffle && !s.bag.isEmpty()) next = s.list.get(s.bag.getLast());
    else if (!s.shuffle && s.index + 1 < s.list.size()) next = s.list.get(s.index + 1);
    if (next != null) next.write(o, "n");
    return ("\5" + o).getBytes(StandardCharsets.UTF_8);
  }

  private void refresh(Speaker s) {
    for (var entry : views.entrySet()) {
      if (entry.getValue().s != s) continue;
      Player p = Bukkit.getPlayer(entry.getKey());
      if (p != null) send(p, entry.getValue(), false);
    }
  }

  private void send(Player p, View v, boolean open) {
    Speaker s = v.s;
    long now = System.currentTimeMillis();
    JsonObject o = new JsonObject();
    o.addProperty("sp", s.id.toString());
    o.addProperty("status", tick < s.searchingUntil ? "Buscando música…" : s.status);
    o.addProperty("edit", true);
    o.addProperty("volume", s.volume);
    o.addProperty("radius", s.radius);
    o.addProperty("max", maxRadius);
    o.addProperty("index", s.index);
    o.addProperty("time", Math.max(0, s.position(now) / 1000));
    o.addProperty("playing", s.active && !s.paused);
    o.addProperty("shuffle", s.shuffle);
    if (!lights.isEmpty()) o.addProperty("lights", s.lit);
    o.addProperty("size", s.list.size());
    o.addProperty("rev", s.revision);
    Track song = s.current();
    if (song != null) {
      o.addProperty("title", song.title());
      o.addProperty("artist", song.artist());
      o.addProperty("duration", (s.duration() + 500) / 1000);
      o.addProperty("vid", song.id());
      o.addProperty("img", song.image());
    }
    // La cola entera solo viaja cuando cambia: el cliente la guarda, la recorre y la filtra.
    if (open || v.revision != s.revision) {
      v.revision = s.revision;
      JsonArray queue = new JsonArray();
      for (Track t : s.list) {
        JsonArray row = new JsonArray();
        row.add(t.title());
        row.add(t.artist());
        row.add(t.seconds());
        queue.add(row);
      }
      o.add("queue", queue);
    }
    p.sendPluginMessage(this, CHANNEL, ((open ? "\2" : "\3") + o).getBytes(StandardCharsets.UTF_8));
  }

  // ---------------------------------------------------------------- guardado entre reinicios

  /** El parlante de ese mueble: el que ya está en marcha o uno nuevo con lo que tenía guardado. */
  private Speaker speaker(ItemDisplay d) {
    Speaker s = speakers.get(d.getUniqueId());
    if (s != null) return s;
    s = new Speaker(d.getUniqueId(), d, defaultRadius, defaultVolume);
    s.lit = defaultLit;
    load(s, System.currentTimeMillis());
    speakers.put(s.id, s);
    return s;
  }

  /** Si el mueble es un parlante que sonaba al guardarse, vuelve a ponerlo en marcha. */
  private void restore(ItemDisplay d) {
    if (speakers.containsKey(d.getUniqueId()) || !"parlante".equals(tag(d, "mueble"))) return;
    String json = d.getPersistentDataContainer().get(stateKey, PersistentDataType.STRING);
    if (json == null || !json.contains("\"m\":\"play\"")) return;
    Speaker s = speaker(d);
    if (s.active) getLogger().info("Parlante recuperado: «" + s.current().title() + "» desde el segundo " + s.from / 1000 + ".");
  }

  @EventHandler
  public void loaded(EntitiesLoadEvent e) {
    for (Entity entity : e.getEntities()) if (entity instanceof ItemDisplay d) restore(d);
  }

  @EventHandler
  public void unloading(EntitiesUnloadEvent e) {
    long now = System.currentTimeMillis();
    for (Entity entity : e.getEntities()) {
      Speaker s = speakers.get(entity.getUniqueId());
      if (s != null) save(s, now);
    }
  }

  /** Volumen, radio, aleatorio, canción y segundo van en el mueble; la cola, en un archivo aparte. */
  private void save(Speaker s, long now) {
    if (!s.display.isValid()) return;
    JsonObject o = new JsonObject();
    o.addProperty("r", s.radius);
    o.addProperty("v", s.volume);
    o.addProperty("sh", s.shuffle);
    o.addProperty("l", s.lit);
    o.addProperty("i", s.index);
    o.addProperty("t", s.active ? s.position(now) : s.resumeAt);
    o.addProperty("m", s.list.isEmpty() ? "stop" : s.active ? (s.paused ? "pause" : "play") : s.resumeAt > 0 ? "pause" : "stop");
    s.display.getPersistentDataContainer().set(stateKey, PersistentDataType.STRING, o.toString());
    File file = new File(queues, s.id + ".json.gz");
    if (s.savedRevision == s.revision) {
      // Una cola que no cambia también se sigue usando: que la limpieza de las viejas no la borre.
      if (tick % 72000 == 0 && !s.list.isEmpty()) disk.execute(() -> file.setLastModified(System.currentTimeMillis()));
      return;
    }
    s.savedRevision = s.revision;
    if (s.list.isEmpty()) {
      disk.execute(() -> file.delete());
      return;
    }
    JsonArray array = new JsonArray();
    for (Track t : s.list) array.add(t.save());
    String text = array.toString();
    disk.execute(() -> {
      File temp = new File(queues, s.id + ".tmp");
      try (Writer w = new OutputStreamWriter(new GZIPOutputStream(new FileOutputStream(temp)), StandardCharsets.UTF_8)) {
        w.write(text);
      } catch (IOException e) {
        getLogger().warning("No se pudo guardar la cola de un parlante: " + e.getMessage());
        return;
      }
      try {
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      } catch (IOException e) {
        temp.renameTo(file);
      }
    });
  }

  /** Recupera lo guardado de un parlante; si sonaba, sigue donde estaba cuando llegue alguien. */
  private void load(Speaker s, long now) {
    String json = s.display.getPersistentDataContainer().get(stateKey, PersistentDataType.STRING);
    if (json == null) return;
    JsonObject o;
    try {
      o = JsonParser.parseString(json).getAsJsonObject();
      s.radius = Math.clamp(o.get("r").getAsInt(), 3, maxRadius);
      s.volume = Math.clamp(o.get("v").getAsInt(), 0, 100);
      s.shuffle = o.has("sh") && o.get("sh").getAsBoolean();
      if (o.has("l")) s.lit = o.get("l").getAsBoolean();
    } catch (RuntimeException e) {
      return;
    }
    List<Track> tracks = readQueue(s.id);
    if (tracks.isEmpty()) return;
    s.list.addAll(tracks);
    s.revision++;
    s.savedRevision = s.revision;
    s.index = Math.clamp(o.has("i") ? o.get("i").getAsInt() : 0, 0, tracks.size() - 1);
    long at = Math.max(0, o.has("t") ? o.get("t").getAsLong() : 0);
    if (at > tracks.get(s.index).seconds() * 1000L - 3000) at = 0;
    String mode = o.has("m") ? o.get("m").getAsString() : "stop";
    if (mode.equals("play") && activeCount() < limit) s.resume(at, now);
    else if (!mode.equals("stop")) {
      s.resumeAt = at;
      s.status = "En pausa";
    }
  }

  private List<Track> readQueue(UUID id) {
    File file = new File(queues, id + ".json.gz");
    if (!file.isFile()) return List.of();
    try (Reader r = new InputStreamReader(new GZIPInputStream(new FileInputStream(file)), StandardCharsets.UTF_8)) {
      List<Track> tracks = new ArrayList<>();
      for (JsonElement element : JsonParser.parseReader(r).getAsJsonArray()) {
        if (tracks.size() >= MAX_QUEUE) break;
        Track t = Track.parse(element);
        if (t != null) tracks.add(t);
      }
      file.setLastModified(System.currentTimeMillis());
      return tracks;
    } catch (IOException | RuntimeException e) {
      getLogger().warning("No se pudo leer la cola guardada de un parlante: " + e.getMessage());
      return List.of();
    }
  }

  /** Colas de muebles que ya no existen: se borran si nadie las ha usado en 90 días. */
  private void forgetOldQueues() {
    long limit = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(90);
    File[] files = queues.listFiles((dir, name) -> name.endsWith(".json.gz") || name.endsWith(".tmp"));
    if (files == null) return;
    for (File f : files) if (f.lastModified() < limit) f.delete();
  }
}
