package viciont;

import java.io.IOException;
import java.util.Locale;

final class PlaybackError extends IOException {
  final String status;
  final boolean retryTrack;

  PlaybackError(String status, String detail, boolean retryTrack) {
    super(detail);
    this.status = status;
    this.retryTrack = retryTrack;
  }

  static PlaybackError youtube(Throwable error) {
    StringBuilder causes = new StringBuilder();
    for (Throwable cause = error;
        cause != null && causes.length() < 2048;
        cause = cause.getCause()) {
      causes
          .append(cause.getClass().getSimpleName())
          .append(" ")
          .append(cause.getMessage())
          .append(" ");
    }
    String text = causes.toString().toLowerCase(Locale.ROOT);
    String status = "Fallo de YouTube";
    boolean retry = false;
    if (text.contains("sign in") || text.contains("not a bot") || text.contains("login required"))
      status = "YouTube pide validar";
    else if (text.contains("403")) status = "YouTube HTTP 403";
    else if (text.contains("429")) status = "Límite de YouTube";
    else if (text.contains("timed out") || text.contains("timeout")) status = "Tiempo agotado";
    else if (text.contains("unsatisfiedlinkerror") || text.contains("native library"))
      status = "Error de decodificador";
    else if (text.contains("unavailable")
        || text.contains("private video")
        || text.contains("cannot be loaded")
        || text.contains("not available")
        || text.contains("no supported audio")) {
      status = "Vídeo no disponible";
      retry = true;
    }
    String safe =
        causes
            .toString()
            .replaceAll("(?i)https?://\\S+", "[URL]")
            .replaceAll("[\\p{Cntrl}§]+", " ")
            .strip();
    return new PlaybackError(status, safe.substring(0, Math.min(safe.length(), 420)), retry);
  }
}
