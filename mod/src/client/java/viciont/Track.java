package viciont;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.regex.Pattern;

/**
 * Una canción de la cola. {@code id} es un vídeo de YouTube; {@code url} un archivo de audio
 * directo (MP3, OGG…). Si los dos están vacíos es una canción de Spotify, que cada cliente busca
 * en YouTube por título y artista. {@code image} es el código de una portada de i.scdn.co.
 */
record Track(String id, String title, String artist, int seconds, String image, String url) {
  static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{11}");
  static final Pattern IMAGE = Pattern.compile("[0-9a-f]{16,64}");
  /** Los segundos que manda el servidor cuando no sabe cuánto dura. */
  static final int UNKNOWN = 36000;

  Track(String id, String title, String artist, int seconds, String image) {
    this(id, title, artist, seconds, image, "");
  }

  Track {
    if (!ID.matcher(id).matches()) id = "";
    url = safeUrl(url);
    if (!url.isEmpty()) id = "";
    if (!IMAGE.matcher(image).matches()) image = "";
    title = clean(title, 80);
    artist = clean(artist, 80);
  }

  /**
   * Enlace de audio directo aceptable: solo HTTPS al puerto normal y a un dominio público (nunca
   * a una IP, a localhost ni a la red local de quien lo escucha). Devuelve "" si no vale.
   */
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
    String text = value == null ? "" : value.replace(' ', ' ').replaceAll("[\\p{Cntrl}§]", "").strip();
    if (text.codePointCount(0, text.length()) <= max) return text;
    return text.substring(0, text.offsetByCodePoints(0, max)).strip();
  }

  private static String text(JsonObject o, String key) {
    JsonElement e = o.get(key);
    return e != null && e.isJsonPrimitive() ? e.getAsString() : "";
  }

  /** Lee la canción que envía el servidor en la sincronización. */
  static Track read(JsonObject o, String prefix) {
    int seconds = o.has(prefix + "d") ? o.get(prefix + "d").getAsInt() : 0;
    return new Track(
        text(o, prefix + "id"), text(o, prefix + "ti"), text(o, prefix + "ar"), seconds, "", text(o, prefix + "u"));
  }

  JsonObject json() {
    JsonObject o = new JsonObject();
    if (!id.isEmpty()) o.addProperty("id", id);
    if (!url.isEmpty()) o.addProperty("u", url);
    o.addProperty("t", title);
    o.addProperty("a", artist);
    o.addProperty("s", seconds);
    if (!image.isEmpty()) o.addProperty("i", image);
    return o;
  }

  /** Texto de búsqueda en YouTube para canciones sin vídeo o con el vídeo bloqueado. */
  String query() {
    return (title + " " + artist.split("\\s*,\\s*")[0] + " audio").strip();
  }
}
