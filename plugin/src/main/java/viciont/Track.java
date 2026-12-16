package viciont;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.regex.Pattern;

/**
 * Una canción de la cola. {@code id} es un vídeo de YouTube o queda vacío cuando viene de Spotify:
 * entonces cada cliente la busca en YouTube por título y artista. {@code image} es el código de
 * una portada de i.scdn.co. El servidor nunca descarga nada de estos datos.
 */
record Track(String id, String title, String artist, int seconds, String image) {
  private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{11}");
  private static final Pattern IMAGE = Pattern.compile("[0-9a-f]{16,64}");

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
    return new Track(id, title, clean(text(o, "a"), 80), seconds, image);
  }

  void write(JsonObject o, String prefix) {
    o.addProperty(prefix + "id", id);
    o.addProperty(prefix + "ti", title);
    o.addProperty(prefix + "ar", artist);
    o.addProperty(prefix + "d", seconds);
  }
}
