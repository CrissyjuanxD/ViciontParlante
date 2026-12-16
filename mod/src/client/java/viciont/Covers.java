package viciont;

import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.*;
import org.lwjgl.stb.STBImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

/** Portadas de YouTube y Spotify reducidas a 64×64. Solo descarga de i.ytimg.com e i.scdn.co. */
final class Covers {
  static final int SIZE = 64;
  private static final HttpClient HTTP =
      HttpClient.newBuilder()
          .connectTimeout(Duration.ofSeconds(6))
          .followRedirects(HttpClient.Redirect.NORMAL)
          .build();
  private static final Map<String, CompletableFuture<int[]>> CACHE = new ConcurrentHashMap<>();

  private Covers() {}

  /** URL de la portada, o cadena vacía si no hay forma segura de construirla. */
  static String url(String image, String video) {
    if (Track.IMAGE.matcher(image).matches()) return "https://i.scdn.co/image/" + image;
    if (Track.ID.matcher(video).matches()) return "https://i.ytimg.com/vi/" + video + "/mqdefault.jpg";
    return "";
  }

  /** Píxeles ARGB de la portada. */
  static CompletableFuture<int[]> load(String url) {
    if (CACHE.size() > 64) CACHE.clear();
    return CACHE.computeIfAbsent(
        url, u -> CompletableFuture.supplyAsync(() -> fetch(u), Resolver.get().workers));
  }

  private static int[] fetch(String url) {
    try {
      var request =
          HttpRequest.newBuilder(URI.create(url))
              .timeout(Duration.ofSeconds(10))
              .header("User-Agent", "Mozilla/5.0")
              .GET()
              .build();
      var response = HTTP.send(request, HttpResponse.BodyHandlers.ofInputStream());
      byte[] data;
      try (var body = response.body()) {
        if (response.statusCode() != 200) throw new IOException("HTTP " + response.statusCode());
        data = body.readNBytes(2_000_001);
      }
      if (data.length > 2_000_000) throw new IOException("Imagen demasiado grande");
      return decode(data);
    } catch (Exception e) {
      throw new CompletionException(e);
    }
  }

  /** Recorta el centro en cuadrado y lo reduce promediando píxeles. */
  private static int[] decode(byte[] data) throws IOException {
    ByteBuffer input = MemoryUtil.memAlloc(data.length);
    try (MemoryStack stack = MemoryStack.stackPush()) {
      input.put(data).flip();
      IntBuffer w = stack.mallocInt(1), h = stack.mallocInt(1), channels = stack.mallocInt(1);
      ByteBuffer pixels = STBImage.stbi_load_from_memory(input, w, h, channels, 4);
      if (pixels == null) throw new IOException(STBImage.stbi_failure_reason());
      try {
        int width = w.get(0), height = h.get(0), side = Math.min(width, height);
        int left = (width - side) / 2, top = (height - side) / 2;
        int[] out = new int[SIZE * SIZE];
        for (int ty = 0; ty < SIZE; ty++)
          for (int tx = 0; tx < SIZE; tx++) {
            int x0 = left + tx * side / SIZE, x1 = Math.max(x0 + 1, left + (tx + 1) * side / SIZE);
            int y0 = top + ty * side / SIZE, y1 = Math.max(y0 + 1, top + (ty + 1) * side / SIZE);
            long r = 0, g = 0, b = 0, n = 0;
            for (int y = y0; y < y1; y++)
              for (int x = x0; x < x1; x++) {
                int i = (y * width + x) * 4;
                r += pixels.get(i) & 255;
                g += pixels.get(i + 1) & 255;
                b += pixels.get(i + 2) & 255;
                n++;
              }
            out[ty * SIZE + tx] = 0xff000000 | (int) (r / n) << 16 | (int) (g / n) << 8 | (int) (b / n);
          }
        return out;
      } finally {
        STBImage.stbi_image_free(pixels);
      }
    } finally {
      MemoryUtil.memFree(input);
    }
  }
}
