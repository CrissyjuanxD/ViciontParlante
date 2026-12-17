package viciont;

import com.google.gson.*;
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
 * Convierte enlaces en canciones (título, artista, duración) y canciones en enlaces que WaterMedia
 * reproduce. Se ejecuta en el PC de cada jugador, con su propia conexión.
 */
final class Resolver implements AutoCloseable {
  private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("ViciontParlante");
  static final int MAX = 500;
  private static Resolver instance;

  final ExecutorService workers =
      Executors.newFixedThreadPool(
          4, r -> Thread.ofPlatform().daemon().name("ViciontParlante-carga").unstarted(r));
  private final HttpClient http =
      HttpClient.newBuilder()
          .connectTimeout(Duration.ofSeconds(7))
          .followRedirects(HttpClient.Redirect.NORMAL)
          .build();
  private final YouTube youtube = new YouTube(http);
  /** Búsquedas ya hechas: la misma canción no se vuelve a buscar. */
  private final Map<String, List<YouTube.Hit>> searches =
      Collections.synchronizedMap(
          new LinkedHashMap<>(64, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, List<YouTube.Hit>> eldest) {
              return size() > 200;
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

  @Override
  public void close() {
    workers.shutdownNow();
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
      List<Track> tracks = spotify(m.group(1), m.group(2));
      if (!tracks.isEmpty()) prefetch(tracks.getFirst()); // busca y prepara la primera ya
      return tracks;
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
      if (Track.ID.matcher(id).matches()) Media.preload(watch(id));
      List<Track> tracks = new ArrayList<>();
      for (YouTube.Hit hit : youtube.playlist(list, MAX)) tracks.add(track(hit));
      if (!tracks.isEmpty() && !Track.ID.matcher(id).matches()) Media.preload(watch(tracks.getFirst().id()));
      if (!tracks.isEmpty() || id.isEmpty()) return tracks;
    }
    if (!Track.ID.matcher(id).matches()) throw new IllegalArgumentException("Enlace no válido");
    // WaterMedia empieza a preparar el audio mientras se leen título y duración: quien pega el
    // enlace suele ser el primero en oírlo.
    Media.preload(watch(id));
    try {
      return List.of(track(youtube.video(id)));
    } catch (IllegalArgumentException e) {
      throw e;
    } catch (Exception e) {
      return List.of(fromWaterMedia(id, e));
    }
  }

  /** Si la web de YouTube no da la ficha, los datos salen de WaterMedia (que ya deja el audio listo). */
  private static Track fromWaterMedia(String id, Exception failure) throws Exception {
    try {
      var source = Media.resolve(watch(id), 90_000).source(0);
      var info = source == null ? null : source.metadata();
      if (info != null && info.durationMs() > 0 && info.title() != null && !info.title().isBlank())
        return new Track(
            id,
            info.title(),
            Objects.toString(info.author(), "").replaceFirst(" - Topic$", ""),
            (int) Math.min(info.durationMs() / 1000, 36000),
            "");
    } catch (Exception e) {
      failure.addSuppressed(e);
    }
    throw failure;
  }

  private static Track track(YouTube.Hit hit) {
    return new Track(hit.id(), hit.title(), hit.author(), hit.seconds(), "");
  }

  static URI watch(String id) {
    return URI.create("https://www.youtube.com/watch?v=" + id);
  }

  /** Un archivo de audio directo (MP3, OGG, M4A, FLAC, WAV…) en un enlace HTTPS público. */
  private Track file(String link) throws Exception {
    String url = Track.safeUrl(link);
    if (url.isEmpty())
      throw new IllegalArgumentException("Usa YouTube, Spotify o un enlace HTTPS a un audio");
    int seconds;
    String title = "", artist = "";
    try {
      var mrl = Media.resolve(URI.create(url), 30_000);
      seconds = Media.probe(mrl);
      var source = mrl.source(0);
      if (source != null && source.metadata() != null) {
        title = Objects.toString(source.metadata().title(), "");
        artist = Objects.toString(source.metadata().author(), "");
      }
    } catch (Exception e) {
      throw new IllegalArgumentException("No es un archivo de audio compatible");
    }
    if (seconds <= 0) throw new IllegalArgumentException("Solo archivos de audio, no radios");
    if (title.isBlank()) {
      String path = URI.create(url).getPath();
      title = URLDecoder.decode(path.substring(path.lastIndexOf('/') + 1), StandardCharsets.UTF_8)
          .replaceFirst("\\.[A-Za-z0-9]{2,5}$", "");
      if (title.isBlank()) title = URI.create(url).getHost();
    }
    if (artist.isBlank()) artist = URI.create(url).getHost();
    return new Track("", Track.clean(title, 120), Track.clean(artist, 80), seconds, "", url);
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
      // Se ignora isPlayable: el audio sale de YouTube, no de Spotify.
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
   * Versiones de la canción encontradas en YouTube, por relevancia y con duración parecida. Sirve
   * para las canciones de Spotify y como respaldo cuando el vídeo exacto no se puede reproducir.
   */
  /** Búsquedas en curso: si la misma canción se pide dos veces a la vez, se espera a la primera. */
  private final Map<String, CompletableFuture<List<YouTube.Hit>>> running = new ConcurrentHashMap<>();

  List<YouTube.Hit> search(Track track) throws Exception {
    String key = track.query() + "|" + track.seconds();
    List<YouTube.Hit> cached = searches.get(key);
    if (cached != null) return cached;
    CompletableFuture<List<YouTube.Hit>> mine = new CompletableFuture<>();
    CompletableFuture<List<YouTube.Hit>> other = running.putIfAbsent(key, mine);
    if (other != null) {
      try {
        return other.get(15, TimeUnit.SECONDS);
      } catch (ExecutionException e) {
        throw e.getCause() instanceof Exception cause ? cause : e;
      }
    }
    try {
      List<YouTube.Hit> result = find(track, key);
      mine.complete(result);
      return result;
    } catch (Exception e) {
      mine.completeExceptionally(e);
      throw e;
    } finally {
      running.remove(key);
    }
  }

  private List<YouTube.Hit> find(Track track, String key) throws Exception {
    // Primero YouTube Music (el audio oficial del disco); YouTube, a la vez, por si no está ahí.
    String artist = track.artist().split("\\s*,\\s*")[0];
    var music = youtube.music((track.title() + " " + artist).strip()).exceptionally(e -> List.of());
    List<YouTube.Hit> hits;
    Exception failure = null;
    try {
      hits = youtube.search(track.query(), 8);
    } catch (Exception e) {
      hits = List.of();
      failure = e;
    }
    YouTube.Hit song = null;
    try {
      song = official(track, music.get(4, TimeUnit.SECONDS));
    } catch (Exception ignored) {
    }
    if (hits.isEmpty() && song == null) {
      if (failure != null) throw failure;
      throw new IOException("YouTube no encontró la canción");
    }
    List<YouTube.Hit> result = hits.isEmpty() ? List.of() : rank(track, hits);
    if (song != null) {
      List<YouTube.Hit> merged = new ArrayList<>();
      merged.add(song);
      for (YouTube.Hit h : result) if (!h.id().equals(song.id()) && merged.size() < 3) merged.add(h);
      result = List.copyOf(merged);
    }
    LOG.info("«{}»: {} ({})", track.title(),
        song != null ? "canción oficial de YouTube Music" : "vídeo de YouTube", result.getFirst().id());
    searches.put(key, result);
    return result;
  }

  /**
   * La canción oficial de YouTube Music (audio del disco) que corresponde a la de Spotify: misma
   * duración (±3 s) y mismo artista o mismo título. Null si no hay ninguna clara.
   */
  static YouTube.Hit official(Track wanted, List<YouTube.Song> songs) {
    String artist = plain(wanted.artist().split("\\s*,\\s*")[0]);
    String title = plain(wanted.title().replaceFirst("\\s*(?:[(\\[]|\\s[-–]\\s).*$", ""));
    for (YouTube.Song s : songs) {
      if (!s.official()) continue;
      YouTube.Hit h = s.hit();
      if (Math.abs(h.seconds() - wanted.seconds()) > 3) continue;
      String hitArtist = plain(h.author()), hitTitle = plain(h.title());
      boolean sameArtist = !artist.isEmpty() && !hitArtist.isEmpty()
          && (hitArtist.contains(artist) || artist.contains(hitArtist));
      boolean sameTitle = !title.isEmpty() && (hitTitle.contains(title) || title.contains(hitTitle));
      if (sameArtist || sameTitle) return h;
    }
    return null;
  }

  /** Minúsculas, sin tildes ni signos: «Beyoncé – Halo!» → «beyoncehalo». */
  private static String plain(String s) {
    return java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD)
        .replaceAll("\\p{M}", "")
        .toLowerCase(Locale.ROOT)
        .replaceAll("[^\\p{L}\\p{N}]", "");
  }

  /** Vídeos de YouTube con duración parecida, por relevancia y por lo que parece el audio original. */
  private List<YouTube.Hit> rank(Track track, List<YouTube.Hit> hits) {
    int tolerance = Math.max(15, track.seconds() / 10);
    List<YouTube.Hit> close = new ArrayList<>();
    for (YouTube.Hit h : hits) if (Math.abs(h.seconds() - track.seconds()) <= tolerance) close.add(h);
    List<YouTube.Hit> result =
        close.isEmpty() ? new ArrayList<>(hits.subList(0, Math.min(2, hits.size()))) : close;
    // Orden estable: primero la relevancia de YouTube, corregida por lo que parece el audio original.
    Map<YouTube.Hit, Integer> rank = new HashMap<>();
    for (int i = 0; i < hits.size(); i++) rank.put(hits.get(i), i * 2 + score(track, hits.get(i)));
    result.sort(Comparator.comparingInt(rank::get));
    return List.copyOf(result.subList(0, Math.min(3, result.size())));
  }

  private static final Pattern VARIANT =
      Pattern.compile(
          "\\b(live|en vivo|ao vivo|cover|remix|8d|slowed|sped up|speed up|nightcore|karaoke|"
              + "instrumental|432 ?hz|reverb|acoustic|acústic[oa]|bass boosted|1 hour|1 hora)\\b");

  /** Puntos de penalización: menos es mejor. */
  private static int score(Track wanted, YouTube.Hit hit) {
    String title = hit.title().toLowerCase(Locale.ROOT);
    String author = hit.author().toLowerCase(Locale.ROOT);
    String original = wanted.title().toLowerCase(Locale.ROOT);
    String artist = wanted.artist().split("\\s*,\\s*")[0].toLowerCase(Locale.ROOT);
    int points = Math.abs(hit.seconds() - wanted.seconds()) / 4;
    if (!artist.isBlank() && author.contains(artist)) points -= 4;
    if (title.contains("official audio") || title.contains("audio oficial")) points -= 4;
    if (title.contains("lyric") || title.contains("letra")) points += 2;
    Matcher variant = VARIANT.matcher(title);
    if (variant.find() && !original.contains(variant.group(1))) points += 10;
    return points;
  }

  /** Enlaces a intentar, en orden, para una canción. */
  List<URI> candidates(Track track) throws Exception {
    if (!track.url().isEmpty()) return List.of(URI.create(track.url()));
    if (!track.id().isEmpty()) return List.of(watch(track.id()));
    List<URI> out = new ArrayList<>();
    for (YouTube.Hit hit : search(track)) out.add(watch(hit.id()));
    return out;
  }

  /** Otras versiones de una canción de YouTube cuyo vídeo no se pudo reproducir. */
  List<URI> alternatives(Track track) throws Exception {
    List<URI> out = new ArrayList<>();
    for (YouTube.Hit hit : search(track)) if (!hit.id().equals(track.id())) out.add(watch(hit.id()));
    return out;
  }

  /** Resuelve la siguiente canción en segundo plano para que empiece sin esperas. */
  void prefetch(Track track) {
    workers.execute(
        () -> {
          try {
            Media.preload(candidates(track).getFirst());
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

  /** Junta los mensajes de las causas y de las excepciones suprimidas . */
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
    if (text.contains("watermedia") && (text.contains("noclassdef") || text.contains("not loaded")))
      return "Instala WaterMedia";
    if (text.contains("blacklist") || text.contains("whitelist") || text.contains("blocked site"))
      return "Sitio bloqueado en WaterMedia";
    if (text.contains("requires login") || text.contains("sign in") || text.contains("not a bot"))
      return "Bloqueo de YouTube";
    if ((text.contains("age") && text.contains("restrict")) || text.contains("mature"))
      return "Restringido por edad";
    if (text.contains("429")) return "YouTube limita las peticiones";
    if (text.contains("unknownhost") || text.contains("connectexception") || text.contains("no route"))
      return "Sin conexión";
    if (text.contains("timed out") || text.contains("timeout"))
      return "Tiempo agotado";
    if (text.contains("ffmpeg") || text.contains("no media backend")) return "WaterMedia sin FFmpeg";
    if (text.contains("spotify")) return "Spotify no respondió";
    if (text.contains("no encontró")) return "No está en YouTube";
    if (text.contains("unavailable") || text.contains("not available") || text.contains("private")
        || text.contains("no disponible")) return "Vídeo no disponible";
    return "No se pudo reproducir";
  }
}
