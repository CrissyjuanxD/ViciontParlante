package viciont;

import com.google.gson.*;
import com.sedmelluq.discord.lavaplayer.format.Pcm16AudioDataFormat;
import com.sedmelluq.discord.lavaplayer.container.MediaContainerRegistry;
import com.sedmelluq.discord.lavaplayer.player.DefaultAudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.source.http.HttpAudioSourceManager;
import com.sedmelluq.discord.lavaplayer.track.*;
import dev.lavalink.youtube.YoutubeAudioSourceManager;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;

/**
 * Convierte enlaces en canciones y canciones en pistas reproducibles. Se ejecuta en el PC de cada
 * jugador, con su propia conexión. El enlace del audio de YouTube lo da WaterMedia; los archivos
 * de audio directos (MP3, OGG…) se leen tal cual.
 */
final class Resolver implements AutoCloseable {
  static final int RATE = 48000;
  static final int MAX = 100;
  private static Resolver instance;

  final DefaultAudioPlayerManager manager = new DefaultAudioPlayerManager();
  private final YoutubeAudioSourceManager youtube = new YoutubeAudioSourceManager();
  final ExecutorService workers =
      Executors.newFixedThreadPool(
          4, r -> Thread.ofPlatform().daemon().name("ViciontParlante-carga").unstarted(r));
  private final HttpClient http =
      HttpClient.newBuilder()
          .connectTimeout(Duration.ofSeconds(7))
          .followRedirects(HttpClient.Redirect.NORMAL)
          .build();
  /** Enlaces de audio de YouTube ya resueltos, hasta que caducan (unas horas). */
  private final Map<String, WaterMediaBridge.Audio> streams =
      Collections.synchronizedMap(
          new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, WaterMediaBridge.Audio> eldest) {
              return size() > 64;
            }
          });
  private volatile String googleAgent;
  private final Map<String, List<AudioTrack>> cache =
      Collections.synchronizedMap(
          new LinkedHashMap<>(64, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, List<AudioTrack>> eldest) {
              return size() > 300;
            }
          });

  static synchronized Resolver get() {
    if (instance == null) instance = new Resolver();
    return instance;
  }

  static synchronized void shutdown() {
    if (instance != null) instance.close();
    instance = null;
  }

  Resolver() {
    // 48 kHz mono: el formato que el motor de sonido de Minecraft puede situar en el espacio.
    manager.getConfiguration().setOutputFormat(new Pcm16AudioDataFormat(1, RATE, 960, false));
    manager.setUseSeekGhosting(false);
    manager.setFrameBufferDuration(2000); // el búfer principal es la cola de Feed
    manager.setPlayerCleanupThreshold(TimeUnit.MINUTES.toMillis(2));
    youtube.setPlaylistPageCount(1);
    youtube
        .getHttpInterfaceManager()
        .configureRequests(
            config ->
                org.apache.http.client.config.RequestConfig.copy(config)
                    .setConnectTimeout(8000)
                    .setConnectionRequestTimeout(8000)
                    .setSocketTimeout(15000)
                    .build());
    // YouTube (búsquedas y datos) y HTTPS (audio de YouTube y archivos directos). Nunca archivos
    // locales: los enlaces directos pasan antes por Track.safeUrl.
    manager.registerSourceManager(youtube);
    var direct = new HttpAudioSourceManager(MediaContainerRegistry.DEFAULT_REGISTRY);
    direct.configureRequests(
        config ->
            org.apache.http.client.config.RequestConfig.copy(config)
                .setConnectTimeout(8000)
                .setConnectionRequestTimeout(8000)
                .setSocketTimeout(15000)
                .build());
    // googlevideo.com exige el mismo User-Agent con el que WaterMedia obtuvo el enlace.
    direct.configureBuilder(
        builder ->
            builder.addInterceptorFirst(
                (org.apache.http.HttpRequestInterceptor)
                    (request, context) -> {
                      String agent = googleAgent;
                      var host = org.apache.http.client.protocol.HttpClientContext.adapt(context).getTargetHost();
                      if (agent != null && host != null && host.getHostName().endsWith(".googlevideo.com"))
                        request.setHeader("User-Agent", agent);
                    }));
    manager.registerSourceManager(direct);
  }

  @Override
  public void close() {
    workers.shutdownNow();
    manager.shutdown();
    http.shutdownNow();
  }

  // ---------------------------------------------------------------- enlaces

  CompletableFuture<List<Track>> resolveLink(String link) {
    return CompletableFuture.supplyAsync(
        () -> {
          try {
            return load(link);
          } catch (RuntimeException e) {
            throw e;
          } catch (Exception e) {
            throw new CompletionException(e);
          }
        },
        workers);
  }

  private static String query(URI uri, String key) {
    for (String arg : Objects.toString(uri.getRawQuery(), "").split("&"))
      if (arg.startsWith(key + "="))
        return URLDecoder.decode(arg.substring(key.length() + 1), StandardCharsets.UTF_8);
    return "";
  }

  List<Track> load(String input) throws Exception {
    String text = input.strip();
    if (!text.contains("://")) text = "https://" + text;
    URI uri;
    try {
      uri = URI.create(text);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("Enlace no válido");
    }
    if (!"https".equalsIgnoreCase(uri.getScheme()) && !"http".equalsIgnoreCase(uri.getScheme()))
      throw new IllegalArgumentException("Enlace no válido");
    String host = Objects.toString(uri.getHost(), "").toLowerCase(Locale.ROOT);
    String path = Objects.toString(uri.getPath(), "");
    if (host.equals("open.spotify.com")) {
      Matcher m =
          Pattern.compile("/(?:intl-[a-z-]+/)?(track|album|playlist)/([a-zA-Z0-9]{22})/?")
              .matcher(path);
      if (!m.matches()) throw new IllegalArgumentException("Enlace de Spotify no admitido");
      return spotify(m.group(1), m.group(2));
    }
    if (!Set.of("www.youtube.com", "youtube.com", "music.youtube.com", "m.youtube.com", "youtu.be")
        .contains(host)) return List.of(file(uri.toASCIIString()));
    String id =
        host.equals("youtu.be")
            ? path.replaceFirst("^/", "")
            : path.startsWith("/shorts/") || path.startsWith("/live/")
                ? path.substring(path.indexOf('/', 1) + 1)
                : query(uri, "v");
    id = id.replaceFirst("[/?#].*$", "");
    String list = query(uri, "list");
    // Un enlace con list= carga la lista. Las mezclas automáticas (RD...) se tratan como vídeo.
    if (list.matches("[a-zA-Z0-9_-]{2,100}") && (!list.startsWith("RD") || id.isEmpty())) {
      List<Track> tracks = tracks(items("https://www.youtube.com/playlist?list=" + list));
      if (!tracks.isEmpty() || id.isEmpty()) return tracks;
    }
    if (!Track.ID.matcher(id).matches()) throw new IllegalArgumentException("Enlace no válido");
    return List.of(video(id));
  }

  /** Un archivo de audio directo (MP3, OGG, M4A, FLAC, WAV…) en un enlace HTTPS público. */
  private Track file(String link) throws Exception {
    String url = Track.safeUrl(link);
    if (url.isEmpty())
      throw new IllegalArgumentException("Usa YouTube, Spotify o un enlace HTTPS a un audio");
    List<AudioTrack> found;
    try {
      found = items(url);
    } catch (Exception e) {
      throw new IllegalArgumentException("No es un archivo de audio compatible");
    }
    if (found.isEmpty()) throw new IllegalArgumentException("No es un archivo de audio compatible");
    AudioTrack t = found.getFirst();
    if (t.getInfo().isStream || seconds(t) <= 0)
      throw new IllegalArgumentException("Solo archivos de audio, no radios");
    String title = Objects.toString(t.getInfo().title, "");
    if (title.isBlank() || title.equals("Unknown title")) {
      String path = URI.create(url).getPath();
      title = URLDecoder.decode(path.substring(path.lastIndexOf('/') + 1), StandardCharsets.UTF_8)
          .replaceFirst("\\.[A-Za-z0-9]{2,5}$", "");
      if (title.isBlank()) title = URI.create(url).getHost();
    }
    String artist = Objects.toString(t.getInfo().author, "");
    if (artist.equals("Unknown artist")) artist = "";
    if (artist.isBlank()) artist = URI.create(url).getHost();
    cache.put("u:" + url, List.of(t));
    return new Track("", title, artist, seconds(t), "", url);
  }

  /** Datos de un vídeo. Si YouTube bloquea la ficha, se buscan por título con su oEmbed. */
  private Track video(String id) throws Exception {
    try {
      List<Track> found = tracks(List.of(direct(id)));
      if (!found.isEmpty()) return found.getFirst();
    } catch (Exception blocked) {
      Track fallback = videoFromSearch(id);
      if (fallback != null) return fallback;
      throw blocked;
    }
    throw new IOException("Vídeo no disponible");
  }

  private Track videoFromSearch(String id) {
    try {
      String body =
          new String(
              get(
                  "https://www.youtube.com/oembed?format=json&url=https://www.youtube.com/watch?v="
                      + id,
                  200_000),
              StandardCharsets.UTF_8);
      JsonObject o = JsonParser.parseString(body).getAsJsonObject();
      String title = o.get("title").getAsString();
      for (AudioTrack t : items("ytsearch:" + title)) {
        if (!t.getIdentifier().equals(id)) continue;
        List<Track> found = tracks(List.of(t));
        if (!found.isEmpty()) return found.getFirst();
      }
    } catch (Exception ignored) {
    }
    return null;
  }

  private List<AudioTrack> items(String source) throws Exception {
    AudioItem item = manager.loadItemSync(source);
    if (item instanceof AudioPlaylist list) return list.getTracks();
    if (item instanceof AudioTrack track) return List.of(track);
    return List.of();
  }

  private static int seconds(AudioTrack t) {
    long length = t.getDuration();
    return length > 0 && length != Long.MAX_VALUE ? (int) Math.min(length / 1000, 36000) : 0;
  }

  private static boolean playable(AudioTrack t) {
    var info = t.getInfo();
    String title = Objects.toString(info.title, "");
    return !info.isStream
        && Track.ID.matcher(Objects.toString(info.identifier, "")).matches()
        && !title.isBlank()
        && !title.startsWith("[Private")
        && !title.startsWith("[Deleted")
        && seconds(t) > 0;
  }

  private List<Track> tracks(List<AudioTrack> items) {
    List<Track> result = new ArrayList<>();
    for (AudioTrack t : items) {
      if (!playable(t)) continue;
      cache.put("v:" + t.getIdentifier(), List.of(t));
      result.add(
          new Track(
              t.getIdentifier(),
              t.getInfo().title,
              Objects.toString(t.getInfo().author, "").replaceFirst(" - Topic$", ""),
              seconds(t),
              ""));
      if (result.size() == MAX) break;
    }
    return result;
  }

  private byte[] get(String url, int max) throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(12))
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
            .header("Accept-Language", "es-ES,es;q=0.9,en;q=0.8")
            .GET()
            .build();
    var response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
    try (var body = response.body()) {
      if (response.statusCode() != 200)
        throw new IOException(request.uri().getHost() + " respondió HTTP " + response.statusCode());
      byte[] data = body.readNBytes(max + 1);
      if (data.length > max) throw new IOException("Respuesta demasiado grande");
      return data;
    }
  }

  private static String text(JsonObject o, String key) {
    JsonElement e = o == null ? null : o.get(key);
    return e != null && e.isJsonPrimitive() ? e.getAsString() : "";
  }

  /** Código de la portada de 300 px. Spotify la sirve desde varios dominios. */
  private static String image(JsonObject entity) {
    if (entity == null || !(entity.get("visualIdentity") instanceof JsonObject visual)) return "";
    if (!(visual.get("image") instanceof JsonArray images)) return "";
    String best = "";
    int score = Integer.MAX_VALUE;
    for (JsonElement el : images) {
      if (!el.isJsonObject()) continue;
      JsonObject o = el.getAsJsonObject();
      Matcher m = Pattern.compile("/image/([0-9a-f]{16,64})$").matcher(text(o, "url"));
      int width = o.has("maxWidth") && !o.get("maxWidth").isJsonNull() ? o.get("maxWidth").getAsInt() : 0;
      if (m.find() && Math.abs(width - 300) < score) {
        score = Math.abs(width - 300);
        best = m.group(1);
      }
    }
    return best;
  }

  private List<Track> spotify(String type, String id) throws Exception {
    String html =
        new String(
            get("https://open.spotify.com/embed/" + type + "/" + id, 5_000_000),
            StandardCharsets.UTF_8);
    Matcher m =
        Pattern.compile("<script[^>]*id=\"__NEXT_DATA__\"[^>]*>(.*?)</script>", Pattern.DOTALL)
            .matcher(html);
    if (!m.find()) throw new IOException("Spotify no publicó los datos de la canción");
    JsonObject entity = JsonParser.parseString(m.group(1)).getAsJsonObject();
    for (String k : List.of("props", "pageProps", "state", "data", "entity")) {
      if (!(entity.get(k) instanceof JsonObject next))
        throw new IOException("Spotify no publicó los datos de la canción");
      entity = next;
    }
    String shared = type.equals("album") ? image(entity) : "";
    JsonArray songs = new JsonArray();
    if (type.equals("track")) songs.add(entity);
    else if (entity.get("trackList") instanceof JsonArray list) songs = list;
    List<Track> result = new ArrayList<>();
    for (JsonElement el : songs) {
      if (!el.isJsonObject()) continue;
      JsonObject o = el.getAsJsonObject();
      if (o.has("isPlayable") && !o.get("isPlayable").getAsBoolean()) continue;
      String title = text(o, "title");
      if (title.isBlank()) title = text(o, "name");
      String artist = text(o, "subtitle");
      if (artist.isBlank() && o.get("artists") instanceof JsonArray artists)
        for (JsonElement a : artists)
          if (a.isJsonObject())
            artist += (artist.isEmpty() ? "" : ", ") + text(a.getAsJsonObject(), "name");
      int seconds = 0;
      try {
        seconds = (int) Math.min(o.get("duration").getAsLong() / 1000, 36000);
      } catch (RuntimeException ignored) {
      }
      String cover = type.equals("track") ? image(o) : shared;
      if (!title.isBlank() && seconds > 0) result.add(new Track("", title, artist, seconds, cover));
      if (result.size() >= MAX) break;
    }
    return result;
  }

  // ---------------------------------------------------------------- reproducción

  /**
   * Audio del vídeo listo para reproducir: el enlace lo da WaterMedia y, como último recurso, se
   * prueba el lector de YouTube integrado (que YouTube bloquea casi siempre desde 2026).
   */
  AudioTrack stream(String id) throws Exception {
    Exception failure;
    try {
      WaterMediaBridge.Audio link = streams.get(id);
      if (link == null || link.expires() < System.currentTimeMillis()) {
        link = WaterMediaBridge.audio(id);
        streams.put(id, link);
      }
      if (link.agent() != null) googleAgent = link.agent();
      try {
        List<AudioTrack> found = items(link.url());
        if (found.isEmpty()) throw new IOException("Vídeo sin audio disponible");
        AudioTrack track = found.getFirst();
        track.setUserData(id);
        return track;
      } catch (Exception e) {
        streams.remove(id);
        throw e;
      }
    } catch (Exception e) {
      failure = e;
    }
    try {
      return direct(id);
    } catch (Exception e) {
      // El motivo que importa es el de WaterMedia, no el del lector integrado.
      failure.addSuppressed(e);
      throw failure;
    }
  }

  /** Lo que de verdad se reproduce: las pistas de YouTube pasan por {@link #stream}. */
  AudioTrack prepare(AudioTrack option) throws Exception {
    if (option.getSourceManager() instanceof YoutubeAudioSourceManager)
      return stream(option.getIdentifier());
    return option;
  }

  /** El vídeo exacto de la cola con el lector integrado. Lanza una excepción si YouTube no lo entrega. */
  AudioTrack direct(String id) throws Exception {
    List<AudioTrack> cached = cache.get("v:" + id);
    if (cached != null) return cached.getFirst();
    List<AudioTrack> found = items("https://www.youtube.com/watch?v=" + id);
    if (found.isEmpty()) throw new IOException("Vídeo no disponible");
    cache.put("v:" + id, List.of(found.getFirst()));
    return found.getFirst();
  }

  /**
   * Versiones de la canción encontradas en YouTube, por relevancia y con duración parecida. Sirve
   * para las canciones de Spotify y como respaldo cuando el vídeo exacto está bloqueado.
   */
  List<AudioTrack> search(Track track) throws Exception {
    String key = "s:" + track.query() + "|" + track.seconds();
    List<AudioTrack> cached = cache.get(key);
    if (cached != null) return cached;
    List<AudioTrack> hits = new ArrayList<>();
    for (AudioTrack t : items("ytsearch:" + track.query())) {
      if (playable(t)) hits.add(t);
      if (hits.size() == 8) break;
    }
    if (hits.isEmpty()) throw new IOException("YouTube no encontró la canción");
    int tolerance = Math.max(15, track.seconds() / 10);
    List<AudioTrack> close = new ArrayList<>();
    for (AudioTrack t : hits)
      if (Math.abs(seconds(t) - track.seconds()) <= tolerance) close.add(t);
    List<AudioTrack> result =
        close.isEmpty() ? new ArrayList<>(hits.subList(0, Math.min(2, hits.size()))) : close;
    // Orden estable: primero la relevancia de YouTube, corregida por lo que parece el audio original.
    Map<AudioTrack, Integer> rank = new HashMap<>();
    for (int i = 0; i < hits.size(); i++) rank.put(hits.get(i), i * 2 + score(track, hits.get(i)));
    result.sort(Comparator.comparingInt(rank::get));
    result = List.copyOf(result.subList(0, Math.min(4, result.size())));
    cache.put(key, result);
    return result;
  }

  private static final Pattern VARIANT =
      Pattern.compile(
          "\\b(live|en vivo|ao vivo|cover|remix|8d|slowed|sped up|speed up|nightcore|karaoke|"
              + "instrumental|432 ?hz|reverb|acoustic|acústic[oa]|bass boosted|1 hour|1 hora)\\b");

  /** Puntos de penalización: menos es mejor. */
  private static int score(Track wanted, AudioTrack hit) {
    String title = Objects.toString(hit.getInfo().title, "").toLowerCase(Locale.ROOT);
    String author = Objects.toString(hit.getInfo().author, "").toLowerCase(Locale.ROOT);
    String original = wanted.title().toLowerCase(Locale.ROOT);
    String artist = wanted.artist().split("\\s*,\\s*")[0].toLowerCase(Locale.ROOT);
    int points = Math.abs(seconds(hit) - wanted.seconds()) / 4;
    if (author.endsWith(" - topic")) points -= 6;
    if (!artist.isBlank() && author.contains(artist)) points -= 4;
    if (title.contains("official audio") || title.contains("audio oficial")) points -= 4;
    if (title.contains("lyric") || title.contains("letra")) points += 2;
    Matcher variant = VARIANT.matcher(title);
    if (variant.find() && !original.contains(variant.group(1))) points += 10;
    return points;
  }

  /** Lista ordenada de pistas a intentar para una canción. */
  List<AudioTrack> candidates(Track track) throws Exception {
    if (!track.url().isEmpty()) {
      List<AudioTrack> cached = cache.get("u:" + track.url());
      return cached != null ? cached : items(track.url());
    }
    if (track.id().isEmpty()) return search(track);
    return List.of(stream(track.id()));
  }

  void prefetch(Track track) {
    workers.execute(
        () -> {
          try {
            candidates(track);
          } catch (Exception ignored) {
          }
        });
  }

  // ---------------------------------------------------------------- errores

  static Throwable root(Throwable e) {
    while ((e instanceof CompletionException || e instanceof ExecutionException)
        && e.getCause() != null) e = e.getCause();
    return e;
  }

  /** Junta los mensajes de las causas y de las excepciones suprimidas (YouTube Source guarda ahí el fallo de cada cliente). */
  private static void collect(Throwable t, StringBuilder out, int depth) {
    if (t == null || depth > 6 || out.length() > 8000) return;
    out.append(t.getClass().getSimpleName()).append(' ').append(t.getMessage()).append(' ');
    for (Throwable s : t.getSuppressed()) collect(s, out, depth + 1);
    if (t.getCause() != t) collect(t.getCause(), out, depth + 1);
  }

  /** Mensaje corto para la pantalla del parlante. */
  static String describe(Throwable error) {
    Throwable e = root(error);
    if (e instanceof IllegalArgumentException && e.getMessage() != null) return e.getMessage();
    StringBuilder all = new StringBuilder();
    collect(e, all, 0);
    String text = all.toString().toLowerCase(Locale.ROOT);
    if (text.contains("instala watermedia")) return "Instala WaterMedia";
    if (text.contains("requires login") || text.contains("sign in") || text.contains("not a bot"))
      return "Bloqueo de YouTube";
    if ((text.contains("age") && text.contains("restrict")) || text.contains("mature"))
      return "Restringido por edad";
    if (text.contains("429")) return "YouTube limita las peticiones";
    if (text.contains("unknownhost") || text.contains("connectexception") || text.contains("no route"))
      return "Sin conexión";
    if (text.contains("timed out") || text.contains("timeout"))
      return "Tiempo agotado";
    if (text.contains("unsatisfiedlink") || text.contains("native library"))
      return "Falta el decodificador de audio";
    if (text.contains("spotify")) return "Spotify no respondió";
    if (text.contains("no encontró")) return "No está en YouTube";
    if (text.contains("unavailable") || text.contains("not available") || text.contains("private")
        || text.contains("no disponible")) return "Vídeo no disponible";
    return "No se pudo reproducir";
  }
}
