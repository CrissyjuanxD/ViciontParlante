package viciont;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.logging.Logger;

/** Sesión opcional del servidor. yt-dlp también escribe en su archivo de cookies. */
final class YouTubeSession {
  private final Path file;
  private final Logger log;

  YouTubeSession(Path folder, boolean enabled, Logger log) {
    this.file = enabled ? folder.resolve("youtube-cookies.txt") : null;
    this.log = log;
  }

  boolean enabled() {
    return file != null;
  }

  private byte[] readValidated() throws IOException {
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || !Files.isReadable(file))
      throw new IOException("No se puede leer youtube-cookies.txt");
    byte[] data;
    try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
      data = input.readNBytes(1024 * 1024 + 1);
    }
    if (data.length > 1024 * 1024) throw new IOException("Archivo demasiado grande");
    try (var reader =
        new BufferedReader(
            new InputStreamReader(new ByteArrayInputStream(data), StandardCharsets.UTF_8))) {
      String header = reader.readLine();
      if (header == null
          || !(header.startsWith("# Netscape HTTP Cookie File")
              || header.startsWith("# HTTP Cookie File")))
        throw new IOException("Se requiere formato Netscape");
      boolean found = false;
      for (String row; (row = reader.readLine()) != null; ) {
        if (row.startsWith("#HttpOnly_")) row = row.substring(10);
        else if (row.isBlank() || row.startsWith("#")) continue;
        String[] fields = row.split("\t", 7);
        if (fields.length != 7) throw new IOException("Formato Netscape incorrecto");
        String domain = fields[0].toLowerCase(Locale.ROOT);
        if (!domain.equals("youtube.com") && !domain.endsWith(".youtube.com"))
          throw new IOException("Usa exclusivamente cookies del dominio youtube.com");
        found = true;
      }
      if (!found) throw new IOException("Archivo sin cookies de YouTube");
      return data;
    }
  }

  Music.Diagnostic diagnostic() {
    if (!enabled()) return new Music.Diagnostic("YouTube (sin sesión)", null);
    try {
      Arrays.fill(readValidated(), (byte) 0);
      return new Music.Diagnostic("YouTube (archivo leído, sesión sin verificar)", null);
    } catch (IOException e) {
      return new Music.Diagnostic("YouTube", e.getMessage());
    }
  }

  private void remove(Path copy) {
    try {
      Files.deleteIfExists(copy);
    } catch (IOException e) {
      log.warning("No se pudo retirar el archivo temporal de sesión de YouTube.");
    }
  }

  List<Process> start(ProcessBuilder... pipeline) throws IOException {
    if (!enabled()) return ProcessBuilder.startPipeline(List.of(pipeline));
    byte[] data;
    try {
      data = readValidated();
    } catch (IOException e) {
      throw new PlaybackError("Revisa la sesión", "Archivo de sesión de YouTube no válido", false);
    }
    // Una copia privada por proceso evita escrituras simultáneas sobre el archivo original.
    Path copy = Files.createTempFile("vp-yt-", ".tmp");
    try {
      Files.write(copy, data, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
      pipeline[0].command().addAll(1, List.of("--cookies", copy.toAbsolutePath().toString()));
      List<Process> processes = ProcessBuilder.startPipeline(List.of(pipeline));
      processes.getFirst().onExit().thenRun(() -> remove(copy));
      return processes;
    } catch (IOException | RuntimeException e) {
      remove(copy);
      throw e;
    } finally {
      Arrays.fill(data, (byte) 0);
    }
  }
}
