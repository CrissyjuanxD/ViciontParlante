package viciont;

import com.google.gson.*;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

/**
 * Datos de YouTube (título, canal, duración) con su API web pública: búsquedas, listas y fichas de
 * vídeo. No obtiene audio: el audio lo da WaterMedia.
 */
final class YouTube {
  /** Un vídeo: identificador, título, canal y duración en segundos. */
  record Hit(String id, String title, String author, int seconds) {}

  /**
   * Un resultado de YouTube Music y su tipo: {@code MUSIC_VIDEO_TYPE_ATV} es el audio oficial del
   * disco (los canales «Artista - Topic»), OMV un videoclip oficial y UGC un vídeo de cualquiera.
   */
  record Song(Hit hit, String type) {
    boolean official() {
      return "MUSIC_VIDEO_TYPE_ATV".equals(type);
    }
  }

  private static final String MUSIC_VERSION = "1.20261213.16.00";
  /** Filtro «Canciones» de la búsqueda de YouTube Music. */
  private static final String SONGS_ONLY = "EgWKAQIIAWoMEAQQBRAVEBAQChAR";
  private static final Pattern CLOCK = Pattern.compile("\\d{1,2}(:\\d{2}){1,2}");

  private static final String CLIENT_VERSION = "2.20251201.01.00";
  private static final String VIDEOS_ONLY = "EgIQAQ%3D%3D";
  private final HttpClient http;

  YouTube(HttpClient http) {
    this.http = http;
  }

  List<Hit> search(String query, int limit) throws Exception {
    JsonObject body = new JsonObject();
    body.addProperty("query", query);
    body.addProperty("params", VIDEOS_ONLY);
    List<Hit> hits = new ArrayList<>();
    for (JsonObject v : find(call("search", body), "videoRenderer", new ArrayList<>())) {
      Hit hit =
          hit(
              text(v.get("videoId")),
              runs(v.get("title")),
              runs(v.get("ownerText")),
              clock(simple(v.get("lengthText"))));
      if (hit != null) hits.add(hit);
      if (hits.size() >= limit) break;
    }
    return hits;
  }

  /** Busca canciones en YouTube Music sin bloquear: corre a la vez que la búsqueda de YouTube. */
  CompletableFuture<List<Song>> music(String query) {
    JsonObject client = new JsonObject();
    client.addProperty("clientName", "WEB_REMIX");
    client.addProperty("clientVersion", MUSIC_VERSION);
    client.addProperty("hl", "es");
    client.addProperty("gl", "ES");
    JsonObject context = new JsonObject();
    context.add("client", client);
    JsonObject body = new JsonObject();
    body.add("context", context);
    body.addProperty("query", query);
    body.addProperty("params", SONGS_ONLY);
    var request =
        HttpRequest.newBuilder(URI.create("https://music.youtube.com/youtubei/v1/search?prettyPrint=false"))
            .timeout(Duration.ofSeconds(6))
            .header("Content-Type", "application/json")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
            .header("Origin", "https://music.youtube.com")
            .header("Referer", "https://music.youtube.com/")
            .header("X-YouTube-Client-Name", "67")
            .header("X-YouTube-Client-Version", MUSIC_VERSION)
            .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
            .build();
    return http.sendAsync(request, HttpResponse.BodyHandlers.ofString())
        .thenApply(
            response -> {
              if (response.statusCode() != 200 || response.body().length() > 8_000_000) return List.of();
              return songs(JsonParser.parseString(response.body()).getAsJsonObject());
            });
  }

  /** Resultados de una respuesta de búsqueda de YouTube Music, en el orden en que aparecen. */
  static List<Song> songs(JsonObject response) {
    List<Song> out = new ArrayList<>();
    for (JsonObject card : find(response, "musicCardShelfRenderer", new ArrayList<>())) {
      Song song = song(card.get("title"), card.get("subtitle"));
      if (song != null) out.add(song);
    }
    for (JsonObject item : find(response, "musicResponsiveListItemRenderer", new ArrayList<>())) {
      if (!(item.get("flexColumns") instanceof JsonArray columns) || columns.size() < 2) continue;
      Song song = song(column(columns, 0), column(columns, 1));
      if (song != null && out.stream().noneMatch(s -> s.hit().id().equals(song.hit().id()))) out.add(song);
    }
    return out;
  }

  private static JsonElement column(JsonArray columns, int i) {
    return columns.get(i) instanceof JsonObject c
            && c.get("musicResponsiveListItemFlexColumnRenderer") instanceof JsonObject r
        ? r.get("text")
        : null;
  }

  /** Título con el enlace al vídeo y subtítulo «Canción • Artista • Álbum • 3:33». */
  private static Song song(JsonElement title, JsonElement subtitle) {
    List<JsonObject> watch = find(title, "watchEndpoint", new ArrayList<>());
    if (watch.isEmpty()) return null;
    String id = text(watch.getFirst().get("videoId"));
    String type = "";
    for (JsonObject config : find(watch.getFirst(), "watchEndpointMusicConfig", new ArrayList<>()))
      type = text(config.get("musicVideoType"));
    int seconds = 0;
    StringBuilder artists = new StringBuilder();
    if (subtitle instanceof JsonObject o && o.get("runs") instanceof JsonArray runs) {
      for (JsonElement r : runs) {
        if (!(r instanceof JsonObject run)) continue;
        String t = text(run.get("text")).strip();
        if (CLOCK.matcher(t).matches()) seconds = clock(t);
        boolean artist = false;
        for (JsonObject page : find(run, "browseEndpointContextMusicConfig", new ArrayList<>()))
          artist |= "MUSIC_PAGE_TYPE_ARTIST".equals(text(page.get("pageType")));
        if (artist) artists.append(artists.isEmpty() ? "" : ", ").append(t);
      }
    }
    Hit hit = hit(id, runs(title), artists.toString(), seconds);
    return hit == null ? null : new Song(hit, type);
  }

  /** Vídeos de una lista, página a página (100 por página) hasta {@code limit}. */
  List<Hit> playlist(String list, int limit) throws Exception {
    JsonObject body = new JsonObject();
    body.addProperty("browseId", "VL" + list);
    List<Hit> hits = new ArrayList<>();
    for (int page = 0; page < 10 && hits.size() < limit; page++) {
      JsonObject response;
      try {
        response = call("browse", body);
      } catch (Exception e) {
        if (page == 0) throw e;
        break;
      }
      for (JsonObject v : find(response, "playlistVideoRenderer", new ArrayList<>())) {
        if (v.has("isPlayable") && !v.get("isPlayable").getAsBoolean()) continue;
        Hit hit =
            hit(
                text(v.get("videoId")),
                runs(v.get("title")),
                runs(v.get("shortBylineText")),
                parse(text(v.get("lengthSeconds"))));
        if (hit != null) hits.add(hit);
        if (hits.size() >= limit) break;
      }
      String token = "";
      for (JsonObject c : find(response, "continuationCommand", new ArrayList<>()))
        if (!(token = text(c.get("token"))).isEmpty()) break;
      if (token.isEmpty()) break;
      body = new JsonObject();
      body.addProperty("continuation", token);
    }
    return hits;
  }

  /** Ficha de un vídeo. Si YouTube no la da, la busca por el título que publica en oEmbed. */
  Hit video(String id) throws Exception {
    Exception failure = null;
    try {
      JsonObject body = new JsonObject();
      body.addProperty("videoId", id);
      JsonObject response = call("player", body);
      if (response.get("videoDetails") instanceof JsonObject d) {
        if (d.has("isLiveContent") && d.get("isLiveContent").getAsBoolean() && "0".equals(text(d.get("lengthSeconds"))))
          throw new IllegalArgumentException("Los directos no se pueden poner");
        Hit hit =
            hit(id, text(d.get("title")), text(d.get("author")), parse(text(d.get("lengthSeconds"))));
        if (hit != null) return hit;
      }
    } catch (IllegalArgumentException e) {
      throw e;
    } catch (Exception e) {
      failure = e;
    }
    String title;
    try {
      JsonObject o =
          JsonParser.parseString(
                  get("https://www.youtube.com/oembed?format=json&url=https://www.youtube.com/watch?v=" + id))
              .getAsJsonObject();
      title = text(o.get("title"));
    } catch (Exception e) {
      if (failure != null) e.addSuppressed(failure);
      throw new IOException("Vídeo no disponible", e);
    }
    for (Hit hit : search(title, 10)) if (hit.id().equals(id)) return hit;
    throw new IOException("Vídeo no disponible");
  }

  // ---------------------------------------------------------------- HTTP

  private JsonObject call(String endpoint, JsonObject body) throws Exception {
    JsonObject client = new JsonObject();
    client.addProperty("clientName", "WEB");
    client.addProperty("clientVersion", CLIENT_VERSION);
    client.addProperty("hl", "es");
    client.addProperty("gl", "ES");
    JsonObject context = new JsonObject();
    context.add("client", client);
    body.add("context", context);
    var request =
        HttpRequest.newBuilder(URI.create("https://www.youtube.com/youtubei/v1/" + endpoint + "?prettyPrint=false"))
            .timeout(Duration.ofSeconds(12))
            .header("Content-Type", "application/json")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
            .header("X-YouTube-Client-Name", "1")
            .header("X-YouTube-Client-Version", CLIENT_VERSION)
            .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
            .build();
    return JsonParser.parseString(send(request)).getAsJsonObject();
  }

  private String get(String url) throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(12))
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
            .GET()
            .build();
    return send(request);
  }

  private String send(HttpRequest request) throws Exception {
    var response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
    try (var in = response.body()) {
      if (response.statusCode() == 429) throw new IOException("YouTube respondió HTTP 429");
      if (response.statusCode() != 200) throw new IOException("YouTube respondió HTTP " + response.statusCode());
      byte[] data = in.readNBytes(8_000_001);
      if (data.length > 8_000_000) throw new IOException("Respuesta demasiado grande");
      return new String(data, StandardCharsets.UTF_8);
    }
  }

  // ---------------------------------------------------------------- JSON

  private static Hit hit(String id, String title, String author, int seconds) {
    if (!Track.ID.matcher(id).matches() || title.isBlank() || seconds <= 0) return null;
    return new Hit(id, title, author.replaceFirst(" - Topic$", ""), Math.min(seconds, 36000));
  }

  /** Todos los objetos con esa clave, en orden, a cualquier profundidad. */
  private static List<JsonObject> find(JsonElement e, String key, List<JsonObject> out) {
    if (e instanceof JsonObject o) {
      for (var entry : o.entrySet()) {
        if (entry.getKey().equals(key) && entry.getValue() instanceof JsonObject hit) out.add(hit);
        else find(entry.getValue(), key, out);
      }
    } else if (e instanceof JsonArray a) for (JsonElement x : a) find(x, key, out);
    return out;
  }

  private static String text(JsonElement e) {
    return e != null && e.isJsonPrimitive() ? e.getAsString() : "";
  }

  private static String simple(JsonElement e) {
    return e instanceof JsonObject o ? text(o.get("simpleText")) : "";
  }

  private static String runs(JsonElement e) {
    if (!(e instanceof JsonObject o)) return "";
    if (o.has("simpleText")) return text(o.get("simpleText"));
    StringBuilder out = new StringBuilder();
    if (o.get("runs") instanceof JsonArray runs)
      for (JsonElement r : runs) if (r instanceof JsonObject run) out.append(text(run.get("text")));
    return out.toString();
  }

  private static int parse(String s) {
    try {
      return Integer.parseInt(s);
    } catch (NumberFormatException e) {
      return 0;
    }
  }

  /** "3:44" o "1:02:03" en segundos. */
  private static int clock(String s) {
    int total = 0;
    for (String part : s.split(":")) {
      int n = parse(part.strip());
      if (part.isBlank()) return 0;
      total = total * 60 + n;
    }
    return total;
  }
}
