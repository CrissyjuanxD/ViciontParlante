package viciont;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

// El jugador ve solo un mensaje breve. El detalle acotado queda para el operador.
final class PlaybackError extends IOException {
  final String status;
  final boolean retryTrack;

  PlaybackError(String status, String detail, boolean retryTrack) {
    super(detail);
    this.status = status;
    this.retryTrack = retryTrack;
  }

  static PlaybackError process(String stage, int exit, String stderr) {
    String lower = stderr.toLowerCase(Locale.ROOT);
    String status = "Falló yt-dlp";
    boolean retry = false;
    if (lower.contains("not a bot")
        || lower.contains("not a robot")
        || lower.contains("confirm you’re")
        || lower.contains("confirm you're")) status = "YouTube pide validar";
    else if (lower.contains("certificate_verify_failed")) status = "Error de certificado";
    else if (lower.contains("private video")
        || lower.contains("video unavailable")
        || lower.contains("not available in your country")) {
      status = "Vídeo restringido";
      retry = true;
    } else if (lower.contains("sign in") || lower.contains("login required"))
      status = "YouTube pide sesión";
    else if (lower.contains("429") && lower.contains("too many requests"))
      status = "Límite de YouTube";
    else if (lower.contains("403") && lower.contains("forbidden")) status = "YouTube HTTP 403";
    else if (lower.contains("timed out") || lower.contains("timeout")) status = "Tiempo agotado";
    else if (lower.contains("name resolution")
        || lower.contains("network is unreachable")
        || lower.contains("unable to download webpage")) status = "Error de conexión";
    else if (stage.equals("FFmpeg")) {
      status = "Error de FFmpeg";
      retry = true;
    } else if (lower.contains("challenge solving") || lower.contains("javascript runtime"))
      status = "Revisa Deno";
    else if (lower.contains("format is not available") || lower.contains("no video formats")) {
      status = "Sin formato de audio";
      retry = true;
    }
    String safe =
        stderr.replaceAll("(?i)https?://\\S+", "[URL]").replaceAll("[\\p{Cntrl}§]+", " ").strip();
    if (safe.length() > 480) safe = safe.substring(safe.length() - 480);
    return new PlaybackError(status, stage + " (salida " + exit + ") " + safe, retry);
  }

  // Vaciar stderr en paralelo evita que se llene el pipe y se bloquee la reproducción.
  static final class Errors {
    private final StringBuilder tail = new StringBuilder();
    private final Thread reader;

    Errors(Process process) {
      reader =
          Thread.ofPlatform()
              .daemon()
              .name("Parlante-stderr")
              .start(
                  () -> {
                    try (var in =
                        new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8)) {
                      char[] buf = new char[1024];
                      for (int n; (n = in.read(buf)) != -1; ) {
                        synchronized (tail) {
                          tail.append(buf, 0, n);
                          if (tail.length() > 4096) tail.delete(0, tail.length() - 4096);
                        }
                      }
                    } catch (IOException ignored) {
                    }
                  });
    }

    String finish() throws InterruptedException {
      reader.join(1000);
      synchronized (tail) {
        return tail.toString();
      }
    }
  }
}
