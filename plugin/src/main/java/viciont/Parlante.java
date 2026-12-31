package viciont;

import com.google.gson.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import org.bukkit.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

public final class Parlante extends JavaPlugin implements Listener {
  static final String CHANNEL = "viciontparlante:player";
  // Cada plugin guarda sus muebles con su propio nombre
  private static final String[] FURNITURE = {"viciont", "quasoplugin"};
  private final Map<UUID, Speaker> speakers = new HashMap<>();
  private final Map<UUID, View> views = new HashMap<>();
  private final Set<UUID> clients = new HashSet<>();
  private final ExecutorService workers = Executors.newFixedThreadPool(5);
  private Music music;
  private int maxRadius, limit;
  private long tick;
  private String lastPlaybackError;
  private String lights = "";
  private boolean connected;
  private final List<Show> shows = new ArrayList<>();
  // Lo último que se buscó: una canción que se repite no se busca otra vez
  private final Map<String, Music.Track> known =
      Collections.synchronizedMap(
          new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Music.Track> e) {
              return size() > 50;
            }
          });

  private void report(PlaybackError error) {
    lastPlaybackError = error.status + " — " + error.getMessage();
    getLogger().warning("[Audio] " + lastPlaybackError);
  }

  public void onEnable() {
    saveDefaultConfig();
    music = new Music();
    getLogger().info("LavaPlayer y YouTube Source iniciados. Controles compartidos.");
    getCommand("parlanteestado")
        .setExecutor(
            (sender, command, label, args) -> {
              sender.sendMessage("§dViciontParlante §7· LavaPlayer 2.2.7 + YouTube Source 1.18.2");
              sender.sendMessage(
                  "§7Parlantes activos: §f"
                      + speakers.values().stream().filter(Speaker::busy).count()
                      + " / "
                      + limit
                      + " §7· Controles para todos a 6 bloques.");
              if (lastPlaybackError != null)
                sender.sendMessage("§eÚltimo fallo desde el arranque: " + lastPlaybackError);
              return true;
            });
    maxRadius = Math.clamp(getConfig().getInt("radio-maximo", 48), 3, 96);
    limit = Math.clamp(getConfig().getInt("max-parlantes", 4), 1, 16);
    prepareLights();
    Bukkit.getPluginManager().registerEvents(this, this);
    Bukkit.getMessenger().registerOutgoingPluginChannel(this, CHANNEL);
    Bukkit.getMessenger()
        .registerIncomingPluginChannel(
            this,
            CHANNEL,
            (channel, p, data) -> {
              if (data.length <= 1024) command(p, new String(data, StandardCharsets.UTF_8));
            });
    Bukkit.getScheduler().runTaskTimer(this, this::update, 1, 1);
  }

  private void prepareLights() {
    if (!Bukkit.getPluginManager().isPluginEnabled("ViciontEffects")) return;
    String effect = getConfig().getString("luces", "conciertos/disco");
    try {
      RadioEfectos.conectar(this);
      connected = true;
      if (effect.isBlank()) return;
      if (Luces.preparar(this, effect)) lights = effect;
      else getLogger().warning("El efecto " + effect + " no está en ViciontEffects. Parlantes sin luces.");
    } catch (RuntimeException | LinkageError e) {
      getLogger().warning("No se pudo conectar con ViciontEffects: " + e);
    }
  }

  public void onDisable() {
    speakers.values().forEach(Speaker::halt);
    speakers.values().forEach(s -> s.shine(false));
    if (connected && Bukkit.getPluginManager().isPluginEnabled("ViciontEffects"))
      RadioEfectos.quitar();
    shows.forEach(s -> s.stream.close());
    shows.clear();
    workers.shutdownNow();
    if (music != null) music.close();
  }

  private Music.Track find(String link) throws Exception {
    String song = Music.single(link);
    if (song == null) throw new PlaybackError("ese enlace no sirve", "Enlace no admitido", false);
    Music.Track track = known.get(song);
    if (track != null) return track;
    var tracks = music.load(song);
    if (tracks.isEmpty())
      throw new PlaybackError("no se puede ver sin permiso", "Sin canciones públicas", false);
    known.put(song, tracks.getFirst());
    return tracks.getFirst();
  }

  private static String why(Throwable e) {
    if (e instanceof PlaybackError p) return p.status;
    if (e instanceof java.net.http.HttpTimeoutException) return "tardó demasiado";
    return "no se pudo leer el enlace (" + e.getClass().getSimpleName() + ")";
  }

  void look(String link, Consumer<Music.Track> ok, Consumer<String> fail) {
    workers.execute(
        () -> {
          Runnable answer;
          try {
            var track = find(link);
            answer = () -> ok.accept(track);
          } catch (Exception | LinkageError e) {
            String text = why(e);
            answer = () -> fail.accept(text);
          }
          if (isEnabled()) Bukkit.getScheduler().runTask(this, answer);
        });
  }

  Show show(
      String link,
      double second,
      double volume,
      java.util.function.Supplier<? extends Collection<? extends Player>> audience) {
    var show = new Show(music.new Stream(), second, volume, audience);
    shows.add(show);
    workers.execute(
        () -> {
          try {
            var track = find(link);
            var playing = show.stream.start(track, second);
            // De Spotify ya se sabe qué vídeo es: la próxima vez empieza antes
            known.put(Music.single(link), playing);
            show.ready = true;
          } catch (InterruptedException e) {
            // La quitaron antes de que cargara
          } catch (Exception | LinkageError e) {
            show.failure = why(e);
            if (e instanceof PlaybackError p) report(p);
          }
        });
    return show;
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
    if (!clients.contains(p.getUniqueId())) {
      p.sendMessage("§dInstala ViciontParlante en tu cliente para escuchar música.");
      return;
    }
    Speaker s = speakers.computeIfAbsent(id, k -> new Speaker(d, hit.getLocation()));
    if (!valid(s, p)) return;
    View view = new View(s);
    view.page = s.index / 5;
    views.put(p.getUniqueId(), view);
    send(p, view, true);
  }

  @EventHandler
  public void quit(PlayerQuitEvent e) {
    UUID id = e.getPlayer().getUniqueId();
    clients.remove(id);
    views.remove(id);
  }

  private final class View {
    final Speaker s;
    int page;
    long last = -1;
    String cover = "";

    View(Speaker s) {
      this.s = s;
    }
  }

  private void command(Player p, String command) {
    UUID id = p.getUniqueId();
    if (command.equals("hello")) {
      clients.add(id);
      return;
    }
    View v = views.get(id);
    if (v == null) return;
    Speaker s = v.s;
    if (command.equals("close") || !valid(s, p)) {
      views.remove(id);
      return;
    }
    if (v.last == tick) return;
    v.last = tick;
    String[] parts = command.split(" ", 2);
    String arg = parts.length == 2 ? parts[1] : "";
    int n = 0;
    if (!arg.isEmpty() && !parts[0].equals("load")) {
      try {
        n = Integer.parseInt(arg);
      } catch (NumberFormatException ex) {
        return;
      }
    }
    switch (parts[0]) {
      case "page" -> v.page = Math.clamp(n, 0, Math.max(0, (s.list.size() - 1) / 5));
      case "radius" -> s.radius = Math.clamp(n, 3, maxRadius);
      case "volume" -> s.volume = Math.clamp(n, 0, 100);
      case "lights" -> s.lit = !lights.isEmpty() && !s.lit;
      case "shuffle" -> {
        s.shuffle = !s.shuffle;
        s.remaining.clear();
      }
      case "stop" -> {
        s.halt();
        s.list.clear();
        s.index = 0;
        s.frame = 0;
        s.cover = "";
        s.status = "En espera";
      }
      case "pause" -> {
        if (s.stream != null) s.paused = !s.paused;
        else if (!s.list.isEmpty() && canStart(s, p)) s.play(s.index, 0);
      }
      case "load", "next", "prev", "pick", "seek" -> {
        if (!canStart(s, p)) return;
        if (parts[0].equals("load")) {
          if (tick < s.nextLoad) return;
          s.nextLoad = tick + 60;
          s.load(arg);
        } else if (!s.list.isEmpty()) {
          int length = s.list.get(s.index).seconds();
          switch (parts[0]) {
            case "next" -> s.next(false);
            case "prev" ->
                s.play(s.history.isEmpty() ? Math.max(0, s.index - 1) : s.history.pop(), 0);
            case "pick" -> {
              if (n >= 0 && n < s.list.size()) {
                s.remember();
                s.play(n, 0);
              }
            }
            case "seek" -> {
              int target = Math.clamp(n, 0, length > 0 ? length - 1 : 3600);
              if (s.stream != null && s.stream.seek(target)) {
                s.frame = target * 20;
                s.stalls = 0;
              } else s.play(s.index, target);
            }
          }
        }
      }
      default -> {
        return;
      }
    }
    send(p, v, false);
  }

  private boolean canStart(Speaker s, Player p) {
    if (tick < s.nextAction) return false;
    if (!s.busy() && speakers.values().stream().filter(Speaker::busy).count() >= limit) {
      p.sendMessage("§cHay demasiados parlantes activos.");
      return false;
    }
    s.nextAction = tick + 10;
    return true;
  }

  private final class Speaker {
    final ItemDisplay display;
    final List<Music.Track> list = new ArrayList<>();
    final List<Integer> remaining = new ArrayList<>();
    final Deque<Integer> history = new ArrayDeque<>();
    int radius = Math.clamp(getConfig().getInt("radio", 15), 3, maxRadius);
    int volume = Math.clamp(getConfig().getInt("volumen", 75), 0, 100);
    int index, frame, version, stalls, failures;
    long nextLoad, nextAction, idle;
    boolean shuffle, paused, loading;
    boolean lit = getConfig().getBoolean("luces-encendidas", false);
    Luces shining;
    final Location floor;
    String cover = "", status = "En espera";
    Music.Stream stream;
    Future<?> task;

    Speaker(ItemDisplay d, Location floor) {
      display = d;
      this.floor = floor;
    }

    // Las luces duran lo que la música: se apagan en pausa y siguen de una canción a otra.
    void shine(boolean on) {
      if (lights.isEmpty()) return;
      try {
        if (shining != null && !shining.encendidas()) {
          shining = null;
          lit = false;
        } else if (on && shining == null) {
          shining = Luces.encender(lights, floor);
          if (shining == null) lit = false;
        } else if (!on && shining != null) {
          shining.apagar();
          shining = null;
        }
      } catch (RuntimeException | LinkageError e) {
        shining = null;
        lit = false;
        getLogger().warning("Fallaron las luces de ViciontEffects: " + e);
      }
    }

    boolean busy() {
      return stream != null || loading;
    }

    void halt() {
      version++;
      if (task != null) task.cancel(true);
      if (stream != null) stream.close();
      stream = null;
      paused = false;
      loading = false;
      stalls = 0;
    }

    <T> void async(Callable<T> fn, Consumer<T> ok, String error) {
      int token = version;
      task =
          workers.submit(
              () -> {
                try {
                  T result = fn.call();
                  if (isEnabled())
                    Bukkit.getScheduler()
                        .runTask(
                            Parlante.this,
                            () -> {
                              if (version == token) ok.accept(result);
                            });
                } catch (Exception | LinkageError ex) {
                  if (!Thread.currentThread().isInterrupted() && isEnabled())
                    Bukkit.getScheduler()
                        .runTask(
                            Parlante.this,
                            () -> {
                              if (version != token) return;
                              PlaybackError issue;
                              if (ex instanceof PlaybackError detail) issue = detail;
                              else if (ex instanceof java.net.http.HttpTimeoutException)
                                issue = new PlaybackError("Tiempo agotado", error, false);
                              else if (ex instanceof IllegalArgumentException && loading)
                                issue =
                                    new PlaybackError(
                                        "Enlace no válido", "Enlace no admitido", false);
                              else
                                issue =
                                    new PlaybackError(
                                        error,
                                        error + " (" + ex.getClass().getSimpleName() + ")",
                                        false);
                              if (loading) {
                                halt();
                                report(issue);
                                status = issue.status;
                              } else playbackFailed(issue);
                            });
                }
              });
    }

    void load(String link) {
      halt();
      failures = 0;
      status = "Buscando música…";
      loading = true;
      list.clear();
      history.clear();
      remaining.clear();
      frame = index = 0;
      cover = "";
      async(
          () -> music.load(link),
          tracks -> {
            loading = false;
            if (tracks.isEmpty()) {
              status = "Sin canciones públicas";
              return;
            }
            list.addAll(tracks);
            play(shuffle ? ThreadLocalRandom.current().nextInt(list.size()) : 0, 0);
          },
          "Error al leer enlace");
    }

    void play(int i, int offset) {
      halt();
      index = i;
      frame = offset * 20;
      cover = "";
      remaining.remove(Integer.valueOf(i));
      views.values().stream().filter(v -> v.s == this).forEach(v -> v.page = i / 5);
      status = "Cargando audio…";
      var track = list.get(i);
      var source = music.new Stream();
      stream = source;
      async(
          () -> source.start(track, offset),
          song -> {
            list.set(i, song);
            int token = version;
            workers.execute(
                () -> {
                  try {
                    String image = music.cover(song);
                    if (isEnabled())
                      Bukkit.getScheduler()
                          .runTask(
                              Parlante.this,
                              () -> {
                                if (version == token) cover = image;
                              });
                  } catch (Exception ignored) {
                  }
                });
          },
          "Audio no disponible");
    }

    void remember() {
      if (history.size() >= 100) history.removeLast();
      history.push(index);
    }

    void next(boolean auto) {
      int next = index + 1;
      if (shuffle && list.size() > 1) {
        if (remaining.isEmpty()) {
          for (int i = 0; i < list.size(); i++) if (i != index) remaining.add(i);
          Collections.shuffle(remaining);
        }
        next = remaining.removeLast();
      } else if (next >= list.size()) {
        if (auto) {
          halt();
          status = "Fin de la lista";
          return;
        }
        next = 0;
      }
      remember();
      play(next, 0);
    }

    void playbackFailed(PlaybackError error) {
      report(error);
      if (error.retryTrack
          && ++failures < Math.min(3, list.size())
          && (shuffle || index + 1 < list.size())) next(true);
      else {
        halt();
        status = error.status;
      }
    }

    byte[] sample() {
      if (loading) {
        if (++stalls > 1200)
          playbackFailed(
              new PlaybackError("Tiempo agotado", "El enlace tardó más de 60 s en cargar", false));
        return null;
      }
      if (stream == null || paused) return null;
      byte[] pcm;
      try {
        pcm = stream.poll();
      } catch (PlaybackError e) {
        playbackFailed(e);
        return null;
      } catch (RuntimeException | LinkageError e) {
        playbackFailed(PlaybackError.youtube(e));
        return null;
      }
      if (pcm != null) {
        stalls = 0;
        failures = 0;
        frame++;
        status = "Reproduciendo";
        return pcm;
      }
      if (stream.ended()) {
        next(true);
      } else if (++stalls > 1200) {
        playbackFailed(new PlaybackError("Tiempo agotado", "60 segundos sin recibir audio", false));
      }
      return null;
    }
  }

  private void update() {
    tick++;
    for (var it = views.entrySet().iterator(); it.hasNext(); ) {
      var entry = it.next();
      Player p = Bukkit.getPlayer(entry.getKey());
      if (p == null || !valid(entry.getValue().s, p)) {
        if (p != null) p.sendPluginMessage(this, CHANNEL, new byte[] {4});
        it.remove();
      } else if (tick % 10 == 0) send(p, entry.getValue(), false);
    }
    Map<Player, byte[]> audio = new HashMap<>();
    for (var it = speakers.values().iterator(); it.hasNext(); ) {
      Speaker s = it.next();
      if (!s.display.isValid() || s.idle > 12000) {
        s.halt();
        s.shine(false);
        it.remove();
        continue;
      }
      s.shine(s.lit && s.busy() && !s.paused);
      if (tick % 20 == 0) {
        boolean watched = views.values().stream().anyMatch(v -> v.s == s);
        s.idle = watched || (s.busy() && !s.paused) ? 0 : s.idle + 20;
      }
      byte[] pcm = s.sample();
      if (pcm == null || s.volume == 0) continue;
      Location pos = s.display.getLocation();
      for (Player p : pos.getWorld().getNearbyPlayers(pos, s.radius))
        mix(audio, p, pcm, (1 - p.getLocation().distance(pos) / s.radius) * s.volume / 100, 1);
    }
    for (var it = shows.iterator(); it.hasNext(); ) {
      Show s = it.next();
      byte[] pcm = s.over() ? null : s.sample();
      if (pcm != null) for (Player p : s.listeners()) mix(audio, p, pcm, s.gain(), 5);
      if (s.over()) {
        s.stream.close();
        it.remove();
      }
    }
    audio.forEach((p, bytes) -> p.sendPluginMessage(this, CHANNEL, bytes));
  }

  // kind: 1, de un parlante; 5, de un efecto, que en el mod usa otro volumen.
  private void mix(Map<Player, byte[]> audio, Player p, byte[] pcm, double gain, int kind) {
    if (gain <= 0 || !clients.contains(p.getUniqueId())) return;
    byte[] out = audio.computeIfAbsent(p, k -> new byte[2401]);
    out[0] = (byte) Math.max(out[0], kind);
    for (int i = 0; i + 1 < pcm.length; i += 2) {
      int value = (pcm[i] & 255) + (pcm[i + 1] << 8);
      int old = (out[i + 1] & 255) + (out[i + 2] << 8);
      int mixed = Math.clamp(old + Math.round(value * gain), -32768, 32767);
      out[i + 1] = (byte) mixed;
      out[i + 2] = (byte) (mixed >> 8);
    }
  }

  private void send(Player p, View v, boolean open) {
    Speaker s = v.s;
    JsonObject o = new JsonObject();
    o.addProperty("status", s.paused ? "En pausa" : s.status);
    o.addProperty("edit", true);
    o.addProperty("volume", s.volume);
    o.addProperty("radius", s.radius);
    o.addProperty("max", maxRadius);
    o.addProperty("index", s.index);
    o.addProperty("time", s.frame / 20);
    o.addProperty("playing", s.busy() && !s.paused);
    o.addProperty("shuffle", s.shuffle);
    if (!lights.isEmpty()) o.addProperty("lights", s.lit);
    o.addProperty("size", s.list.size());
    v.page = Math.min(v.page, Math.max(0, (s.list.size() - 1) / 5));
    o.addProperty("page", v.page);
    if (!s.list.isEmpty()) {
      Music.Track song = s.list.get(s.index);
      o.addProperty("title", song.title());
      o.addProperty("artist", song.artist());
      o.addProperty("duration", song.seconds());
    }
    if (!v.cover.equals(s.cover) || open) {
      v.cover = s.cover;
      o.addProperty("cover", s.cover);
    }
    JsonArray titles = new JsonArray();
    for (int i = v.page * 5; i < Math.min(v.page * 5 + 5, s.list.size()); i++)
      titles.add(s.list.get(i).title());
    o.add("titles", titles);
    byte[] data = ((open ? "\2" : "\3") + o).getBytes(StandardCharsets.UTF_8);
    p.sendPluginMessage(this, CHANNEL, data);
  }
}
