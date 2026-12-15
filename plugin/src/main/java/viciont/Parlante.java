package viciont;

import com.google.gson.*;
import java.io.IOException;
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
  private final Map<UUID, Speaker> speakers = new HashMap<>();
  private final Map<UUID, View> views = new HashMap<>();
  private final Set<UUID> clients = new HashSet<>();
  private final ExecutorService workers = Executors.newFixedThreadPool(5);
  private volatile Music music;
  private volatile String installation = "Preparando audio";
  private int maxRadius, limit;
  private long tick;
  private boolean ownerOnly;

  private boolean checking;
  private YouTubeSession session;
  private String lastPlaybackError;

  private void report(PlaybackError error) {
    // yt-dlp puede incluir datos sensibles en stderr al leer un archivo incorrecto.
    lastPlaybackError =
        session.enabled() ? error.status : error.status + " — " + error.getMessage();
    getLogger().warning("[Audio] " + lastPlaybackError);
  }

  private void prepareTools() {
    var installer =
        new ToolInstaller(getDataFolder().toPath(), getLogger(), message -> installation = message);
    Map<String, String> settings = new HashMap<>();
    for (String key : List.of("yt-dlp", "ffmpeg", "deno"))
      settings.put(key, getConfig().getString(key, key));
    boolean automatic = getConfig().getBoolean("instalacion-automatica", true);
    workers.execute(
        () -> {
          try {
            Music prepared = installer.prepare(settings, automatic, session);
            installation = "Comprobando audio";
            boolean ready = true;
            for (var check : prepared.diagnostics()) {
              if (Thread.currentThread().isInterrupted()) return;
              if (check.error() != null) {
                ready = false;
                getLogger().warning(check.tool() + " - " + check.error());
              }
            }
            if (ready) getLogger().info("Audio listo. yt-dlp, FFmpeg y Deno disponibles.");
            else
              getLogger()
                  .warning(
                      "Revisa /parlanteestado. Si aparece Permission denied, consulta si el"
                          + " alojamiento permite ejecutar programas externos.");
            music = prepared;
          } catch (IOException | RuntimeException error) {
            if (Thread.currentThread().isInterrupted()) return;
            installation = "Error de instalación";
            getLogger().log(java.util.logging.Level.SEVERE, "No se pudo preparar el audio", error);
          }
        });
  }

  public void onEnable() {
    saveDefaultConfig();
    session =
        new YouTubeSession(
            getDataFolder().toPath(), getConfig().getBoolean("sesion-youtube", false), getLogger());
    prepareTools();
    getCommand("parlanteestado")
        .setExecutor(
            (sender, command, label, args) -> {
              sender.sendMessage(
                  "§bViciontParlante §7"
                      + System.getProperty("os.name")
                      + " "
                      + System.getProperty("os.arch"));
              if (music == null) {
                sender.sendMessage(
                    "§e" + installation + ". Consulta la consola para más detalles.");
                return true;
              }
              if (lastPlaybackError != null)
                sender.sendMessage(
                    "§eÚltimo fallo de audio desde el arranque: " + lastPlaybackError);
              if (checking) {
                sender.sendMessage("§eYa hay una comprobación en curso.");
                return true;
              }
              checking = true;
              CompletableFuture.supplyAsync(music::diagnostics, workers)
                  .whenComplete(
                      (results, error) -> {
                        if (!isEnabled()) return;
                        Bukkit.getScheduler()
                            .runTask(
                                this,
                                () -> {
                                  checking = false;
                                  if (error != null)
                                    sender.sendMessage(
                                        "§cNo se pudieron comprobar las herramientas. "
                                            + error.getMessage());
                                  else
                                    results.forEach(result -> sender.sendMessage(result.message()));
                                });
                      });
              return true;
            });
    maxRadius = Math.clamp(getConfig().getInt("radio-maximo", 48), 3, 96);
    limit = Math.clamp(getConfig().getInt("max-parlantes", 4), 1, 16);
    ownerOnly = getConfig().getBoolean("solo-propietario");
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

  public void onDisable() {
    speakers.values().forEach(Speaker::halt);
    workers.shutdownNow();
  }

  static String tag(Entity entity, String key) {
    return entity
        .getPersistentDataContainer()
        .get(new NamespacedKey("quasoplugin", key), PersistentDataType.STRING);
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
    Speaker s = speakers.computeIfAbsent(id, k -> new Speaker(d));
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

  private boolean controls(Player p, Speaker s) {
    if (session.enabled() && !p.hasPermission("viciontparlante.youtube")) return false;
    return !ownerOnly
        || p.hasPermission("viciontparlante.admin")
        || p.getUniqueId().toString().equals(tag(s.display, "mueble_dueno"));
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
    if (!controls(p, s) && !parts[0].equals("page")) return;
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
            case "seek" -> s.play(s.index, Math.clamp(n, 0, length > 0 ? length - 1 : 3600));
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
    if (music == null) {
      p.sendMessage("§dViciontParlante §7" + installation);
      return false;
    }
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
    String cover = "", status = "En espera";
    Music.Stream stream;
    Future<?> task;

    Speaker(ItemDisplay d) {
      display = d;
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
                } catch (Exception ex) {
                  if (!Thread.currentThread().isInterrupted() && isEnabled())
                    Bukkit.getScheduler()
                        .runTask(
                            Parlante.this,
                            () -> {
                              if (version != token) return;
                              PlaybackError issue;
                              if (ex instanceof PlaybackError detail) issue = detail;
                              else if (ex instanceof IOException
                                  && ex.getMessage() != null
                                  && ex.getMessage().startsWith("Cannot run program"))
                                issue =
                                    new PlaybackError(
                                        "Revisa /parlanteestado", ex.getMessage(), false);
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
      if (stream == null || paused) return null;
      byte[] pcm = stream.frames.poll();
      if (pcm != null) {
        stalls = 0;
        failures = 0;
        frame++;
        status = "Reproduciendo";
        return pcm;
      }
      if (stream.ended) {
        if (!stream.frames.isEmpty()) return null;
        if (stream.failure != null) playbackFailed(stream.failure);
        else next(true);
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
        it.remove();
        continue;
      }
      if (tick % 20 == 0) {
        boolean watched = views.values().stream().anyMatch(v -> v.s == s);
        s.idle = watched || (s.busy() && !s.paused) ? 0 : s.idle + 20;
      }
      byte[] pcm = s.sample();
      if (pcm == null || s.volume == 0) continue;
      Location pos = s.display.getLocation();
      for (Player p : pos.getWorld().getNearbyPlayers(pos, s.radius)) {
        if (!clients.contains(p.getUniqueId())) continue;
        double gain = (1 - p.getLocation().distance(pos) / s.radius) * s.volume / 100.0;
        if (gain <= 0) continue;
        byte[] out = audio.computeIfAbsent(p, k -> new byte[2401]);
        out[0] = 1;
        for (int i = 0; i + 1 < pcm.length; i += 2) {
          int value = (pcm[i] & 255) + (pcm[i + 1] << 8);
          int old = (out[i + 1] & 255) + (out[i + 2] << 8);
          int mixed = Math.clamp(old + Math.round(value * gain), -32768, 32767);
          out[i + 1] = (byte) mixed;
          out[i + 2] = (byte) (mixed >> 8);
        }
      }
    }
    audio.forEach((p, bytes) -> p.sendPluginMessage(this, CHANNEL, bytes));
  }

  private void send(Player p, View v, boolean open) {
    Speaker s = v.s;
    JsonObject o = new JsonObject();
    o.addProperty("status", music == null ? installation : s.paused ? "En pausa" : s.status);
    o.addProperty("edit", controls(p, s));
    o.addProperty("volume", s.volume);
    o.addProperty("radius", s.radius);
    o.addProperty("max", maxRadius);
    o.addProperty("index", s.index);
    o.addProperty("time", s.frame / 20);
    o.addProperty("playing", s.busy() && !s.paused);
    o.addProperty("shuffle", s.shuffle);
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
