package viciont;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.net.URI;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Una canción de la cola. {@code id} es un vídeo de YouTube y {@code url} un archivo de audio
 * directo (HTTPS). Si ambos están vacíos viene de Spotify: entonces cada cliente la busca en
 * YouTube por título y artista. {@code image} es el código de una portada de i.scdn.co. El
 * servidor nunca descarga nada de estos datos.
 */
record Track(String id, String title, String artist, int seconds, String image, String url) {
  private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{11}");
  private static final Pattern IMAGE = Pattern.compile("[0-9a-f]{16,64}");

  private static final Pattern SPOTIFY = Pattern.compile("/(?:intl-[a-z-]+/)?track/[a-zA-Z0-9]{22}/?");
  private static final Set<String> YOUTUBE =
      Set.of("www.youtube.com", "youtube.com", "music.youtube.com", "m.youtube.com", "youtu.be");
  /** Lo que se pone de duración cuando no se sabe: el tope de {@link #parse}. */
  private static final int UNKNOWN = 36000;

  /** La canción de un enlace suelto, como el de un efecto; null si no es de una sola canción. */
  static Track single(String link, String title, double seconds) {
    URI uri;
    try {
      uri = URI.create(link.strip());
    } catch (IllegalArgumentException e) {
      return null;
    }
    if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) return null;
    title = clean(title, 80);
    int length = seconds > 0 ? (int) Math.clamp(Math.ceil(seconds), 1, UNKNOWN) : UNKNOWN;
    String host = uri.getHost().toLowerCase(Locale.ROOT);
    String path = uri.getPath();
    if (host.equals("open.spotify.com"))
      return SPOTIFY.matcher(path).matches() ? new Track("", title, "", length, "", "") : null;
    if (YOUTUBE.contains(host)) {
      String id = "";
      if (host.equals("youtu.be")) id = path.replaceFirst("^/", "");
      else if (path.startsWith("/shorts/") || path.startsWith("/live/")) id = path.substring(path.indexOf('/', 1) + 1);
      else if (uri.getRawQuery() != null)
        for (String arg : uri.getRawQuery().split("&")) if (arg.startsWith("v=")) id = arg.substring(2);
      return ID.matcher(id).matches() ? new Track(id, title, "", length, "", "") : null;
    }
    String url = safeUrl(link.strip());
    return url.isEmpty() ? null : new Track("", title, "", length, "", url);
  }

  /** Mismas reglas que el mod: HTTPS, puerto normal y dominio público. "" si no vale. */
  static String safeUrl(String value) {
    if (value == null || value.isEmpty() || value.length() > 500) return "";
    try {
      java.net.URI uri = new java.net.URI(value);
      String host = uri.getHost();
      if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null || uri.getRawUserInfo() != null) return "";
      if (uri.getPort() != -1 && uri.getPort() != 443) return "";
      host = host.toLowerCase(java.util.Locale.ROOT);
      if (!host.matches("[a-z0-9-]+(\\.[a-z0-9-]+)+") || host.matches("[0-9.]+")) return "";
      if (host.equals("localhost") || host.endsWith(".local") || host.endsWith(".lan")
          || host.endsWith(".internal") || host.endsWith(".home.arpa") || host.endsWith(".localhost")) return "";
      return uri.toASCIIString();
    } catch (java.net.URISyntaxException e) {
      return "";
    }
  }

  static String clean(String value, int max) {
    String text = value == null ? "" : value.replaceAll("[\\p{Cntrl}§]", "").strip();
    if (text.codePointCount(0, text.length()) <= max) return text;
    return text.substring(0, text.offsetByCodePoints(0, max)).strip();
  }

  private static String text(JsonObject o, String key) {
    JsonElement e = o.get(key);
    return e != null && e.isJsonPrimitive() ? e.getAsString() : "";
  }

  /** Valida una canción enviada por un cliente. Devuelve null si no es aceptable. */
  static Track parse(JsonElement element) {
    if (element == null || !element.isJsonObject()) return null;
    JsonObject o = element.getAsJsonObject();
    String id = text(o, "id");
    if (!id.isEmpty() && !ID.matcher(id).matches()) return null;
    String url = text(o, "u");
    if (!url.isEmpty()) {
      url = safeUrl(url);
      if (url.isEmpty()) return null;
      id = "";
    }
    String title = clean(text(o, "t"), 80);
    if (title.isEmpty()) return null;
    int seconds;
    try {
      seconds = o.get("s").getAsInt();
    } catch (RuntimeException e) {
      return null;
    }
    // Sin directos ni pistas de más de diez horas.
    if (seconds <= 0 || seconds > 36000) return null;
    String image = text(o, "i");
    if (!IMAGE.matcher(image).matches()) image = "";
    return new Track(id, title, clean(text(o, "a"), 80), seconds, image, url);
  }

  /** Para guardar en disco: mismas claves que lee {@link #parse}. */
  JsonObject save() {
    JsonObject o = new JsonObject();
    if (!id.isEmpty()) o.addProperty("id", id);
    if (!url.isEmpty()) o.addProperty("u", url);
    o.addProperty("t", title);
    if (!artist.isEmpty()) o.addProperty("a", artist);
    o.addProperty("s", seconds);
    if (!image.isEmpty()) o.addProperty("i", image);
    return o;
  }

  void write(JsonObject o, String prefix) {
    o.addProperty(prefix + "id", id);
    if (!url.isEmpty()) o.addProperty(prefix + "u", url);
    o.addProperty(prefix + "ti", title);
    o.addProperty(prefix + "ar", artist);
    o.addProperty(prefix + "d", seconds);
  }
}
