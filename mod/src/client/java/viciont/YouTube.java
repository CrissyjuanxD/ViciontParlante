package viciont;

import com.google.gson.*;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

/**
 * Datos de YouTube (título, canal, duración) con su API web pública: búsquedas, listas y fichas de
 * vídeo. No obtiene audio: el audio lo da WaterMedia.
 */
final class YouTube {
  /** Un vídeo: identificador, título, canal y duración en segundos. */
  record Hit(String id, String title, String author, int seconds) {}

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

  /** Vídeos de una lista, página a página (unos 70 o 100 por página) hasta {@code limit}. */
  List<Hit> playlist(String list, int limit) throws Exception {
    JsonObject body = new JsonObject();
    body.addProperty("browseId", "VL" + list);
    List<Hit> hits = new ArrayList<>();
    for (int page = 0; page < 15 && hits.size() < limit; page++) {
      JsonObject response;
      try {
        response = call("browse", body);
      } catch (Exception e) {
        if (page == 0) throw e;
        break;
      }
      for (JsonObject v : find(response, "playlistVideoRenderer", new ArrayList<>())) {
        if (hits.size() >= limit) break;
        if (v.has("isPlayable") && !v.get("isPlayable").getAsBoolean()) continue;
        Hit hit =
            hit(
                text(v.get("videoId")),
                runs(v.get("title")),
                runs(v.get("shortBylineText")),
                parse(text(v.get("lengthSeconds"))));
        if (hit != null) hits.add(hit);
      }
      // Formato nuevo de YouTube (finales de 2026): cada vídeo de la lista es un lockupViewModel.
      // Sin los estantes de «listas relacionadas» que YouTube pone al final.
      for (JsonObject v : find(response, "lockupViewModel", new ArrayList<>(), "horizontalShelfViewModel")) {
        if (hits.size() >= limit) break;
        if (!"LOCKUP_CONTENT_TYPE_VIDEO".equals(text(v.get("contentType")))) continue;
        Hit hit = lockup(v);
        if (hit != null) hits.add(hit);
      }
      String token = token(response);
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
    // Sin "gl": YouTube usa el país de la conexión del jugador, así no propone vídeos bloqueados
    // en su país (con "gl" fijo a España elegía versiones que fuera de España no se pueden ver).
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

  /** Vídeo de una lista en el formato nuevo: título, canal y la duración de la miniatura. */
  private static Hit lockup(JsonObject v) {
    JsonObject meta = v.get("metadata") instanceof JsonObject m
        && m.get("lockupMetadataViewModel") instanceof JsonObject l ? l : null;
    if (meta == null) return null;
    String title = meta.get("title") instanceof JsonObject t ? text(t.get("content")) : "";
    String author = "";
    if (meta.get("metadata") instanceof JsonObject rows
        && rows.get("contentMetadataViewModel") instanceof JsonObject cm
        && cm.get("metadataRows") instanceof JsonArray list && !list.isEmpty()
        && list.get(0) instanceof JsonObject row && row.get("metadataParts") instanceof JsonArray parts
        && !parts.isEmpty() && parts.get(0) instanceof JsonObject first
        && first.get("text") instanceof JsonObject t) author = text(t.get("content"));
    int seconds = 0;
    for (JsonObject badge : find(v.get("contentImage"), "thumbnailBadgeViewModel", new ArrayList<>())) {
      String label = text(badge.get("text"));
      if (label.matches("\\d{1,2}(:\\d{2}){1,2}")) {
        seconds = clock(label);
        break;
      }
    }
    return hit(text(v.get("contentId")), title, author, seconds);
  }

  /** Código para pedir la página siguiente (puede venir dentro de un innertubeCommand). */
  private static String token(JsonElement response) {
    for (JsonObject c : find(response, "continuationCommand", new ArrayList<>())) {
      String token = text(c.get("token"));
      if (token.isEmpty())
        for (JsonObject inner : find(c.get("innertubeCommand"), "continuationCommand", new ArrayList<>()))
          if (!(token = text(inner.get("token"))).isEmpty()) break;
      if (!token.isEmpty()) return token;
    }
    return "";
  }

  private static Hit hit(String id, String title, String author, int seconds) {
    if (!Track.ID.matcher(id).matches() || title.isBlank() || seconds <= 0) return null;
    return new Hit(id, title, author.replaceFirst(" - Topic$", ""), Math.min(seconds, 36000));
  }

  /** Todos los objetos con esa clave, en orden, a cualquier profundidad. */
  private static List<JsonObject> find(JsonElement e, String key, List<JsonObject> out) {
    return find(e, key, out, null);
  }

  /** Igual, pero sin entrar en los objetos con la clave {@code skip}. */
  private static List<JsonObject> find(JsonElement e, String key, List<JsonObject> out, String skip) {
    if (e instanceof JsonObject o) {
      for (var entry : o.entrySet()) {
        if (entry.getKey().equals(skip)) continue;
        if (entry.getKey().equals(key) && entry.getValue() instanceof JsonObject hit) out.add(hit);
        else find(entry.getValue(), key, out, skip);
      }
    } else if (e instanceof JsonArray a) for (JsonElement x : a) find(x, key, out, skip);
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
