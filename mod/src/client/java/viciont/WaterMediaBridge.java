package viciont;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URI;
import java.time.Instant;
import java.util.List;

/**
 * El audio de YouTube se pide a WaterMedia 3 ({@code PlatformAPI.fetch}): él mantiene yt-dlp y el
 * po_token al día, y este mod no descarga ni ejecuta ningún programa. Se accede por reflexión para
 * no atar la compilación a una versión concreta de WaterMedia.
 */
final class WaterMediaBridge {
  /** Enlace directo al audio y el User-Agent con el que hay que pedirlo. */
  record Audio(String url, long expires, String agent) {}

  private static volatile Method fetch;
  private static volatile boolean missing;

  private WaterMediaBridge() {}

  static boolean available() {
    return method() != null;
  }

  private static Method method() {
    if (fetch != null || missing) return fetch;
    try {
      Class<?> api =
          Class.forName("org.watermedia.api.platform.PlatformAPI", true, WaterMediaBridge.class.getClassLoader());
      fetch = api.getMethod("fetch", URI.class);
    } catch (ReflectiveOperationException | LinkageError e) {
      missing = true;
    }
    return fetch;
  }

  /** Bloquea unos segundos mientras WaterMedia ejecuta yt-dlp. Lanza una excepción con su motivo. */
  static Audio audio(String id) throws Exception {
    Method method = method();
    if (method == null) throw new IOException("Instala WaterMedia 3 para escuchar YouTube");
    Object resolution;
    try {
      resolution = method.invoke(null, URI.create("https://www.youtube.com/watch?v=" + id));
    } catch (InvocationTargetException e) {
      throw e.getCause() instanceof Exception cause ? cause : e;
    }
    if (resolution == null) throw new IOException("WaterMedia no reconoce el enlace");
    List<?> sources = (List<?>) call(resolution, "sources");
    if (sources == null || sources.isEmpty()) throw new IOException("Vídeo no disponible");
    Object source = sources.getFirst();
    // Vídeo: el audio va en pistas aparte, la original primero. Solo audio: en la primera calidad.
    URI link = null;
    if (call(source, "audioTracks") instanceof List<?> tracks && !tracks.isEmpty())
      link = (URI) call(tracks.getFirst(), "uri");
    else if (String.valueOf(call(source, "type")).equals("AUDIO")
        && call(source, "qualities") instanceof List<?> qualities
        && !qualities.isEmpty()) link = (URI) call(qualities.getFirst(), "uri");
    if (link == null || !"https".equalsIgnoreCase(link.getScheme()))
      throw new IOException("Vídeo sin audio disponible");
    String agent = null;
    Object headers = call(source, "headers");
    if (headers != null
        && headers.getClass().getMethod("value", String.class).invoke(headers, "User-Agent") instanceof String ua)
      agent = ua;
    long expires = System.currentTimeMillis() + 3 * 3600_000L;
    if (call(resolution, "expires") instanceof Instant instant)
      expires = Math.min(expires, instant.toEpochMilli() - 600_000L);
    return new Audio(link.toString(), expires, agent);
  }

  private static Object call(Object target, String method) throws ReflectiveOperationException {
    return target.getClass().getMethod(method).invoke(target);
  }
}
