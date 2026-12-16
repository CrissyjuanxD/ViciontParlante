package viciont;

import java.lang.reflect.InvocationTargetException;
import java.net.URI;
import java.time.Instant;
import java.util.List;

/**
 * Si el jugador tiene WATERMeDIA 3 (con sus Binaries), se le pide el enlace del audio: usa su
 * propio yt-dlp, que su autor mantiene al día, y no hace falta descargar nada más. Se accede por
 * reflexión para que el mod funcione igual sin WaterMedia o con otra versión.
 */
final class WaterMediaBridge {
  private static volatile boolean broken;

  private WaterMediaBridge() {}

  /** Enlace del audio, o null si WaterMedia no está disponible o no lo resolvió. */
  static YtDlp.Stream audio(String id) {
    if (broken) return null;
    try {
      Class<?> api = Class.forName("org.watermedia.api.platform.PlatformAPI", true, WaterMediaBridge.class.getClassLoader());
      Object resolution =
          api.getMethod("fetch", URI.class).invoke(null, URI.create("https://www.youtube.com/watch?v=" + id));
      if (resolution == null) return null;
      List<?> sources = (List<?>) call(resolution, "sources");
      if (sources == null || sources.isEmpty()) return null;
      List<?> audio = (List<?>) call(sources.getFirst(), "audioTracks");
      if (audio == null || audio.isEmpty()) return null;
      Object uri = call(audio.getFirst(), "uri");
      if (!(uri instanceof URI link) || !"https".equalsIgnoreCase(link.getScheme())) return null;
      long expires = System.currentTimeMillis() + 3 * 3600_000L;
      if (call(resolution, "expires") instanceof Instant instant)
        expires = Math.min(expires, instant.toEpochMilli() - 600_000L);
      return new YtDlp.Stream(link.toString(), expires);
    } catch (ClassNotFoundException | NoSuchMethodException | LinkageError | ClassCastException e) {
      broken = true; // No está WaterMedia 3: se usa el método propio.
      return null;
    } catch (Exception e) {
      return null; // WaterMedia no pudo con este vídeo: se intenta con el método propio.
    }
  }

  private static Object call(Object target, String method) throws ReflectiveOperationException {
    try {
      var m = target.getClass().getMethod(method);
      m.setAccessible(true);
      return m.invoke(target);
    } catch (InvocationTargetException e) {
      return null;
    }
  }
}
