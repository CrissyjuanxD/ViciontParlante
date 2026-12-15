package viciont;

import com.google.gson.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import java.util.zip.*;

final class ToolInstaller {
  private static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");
  private static final String SUFFIX = WINDOWS ? ".exe" : "";
  private static final int MAX_BINARY = 300 * 1024 * 1024;
  private final Path bin;
  private final Logger log;
  private final Consumer<String> progress;

  ToolInstaller(Path folder, Logger log, Consumer<String> progress) {
    this.bin = folder.resolve("bin").toAbsolutePath();
    this.log = log;
    this.progress = progress;
  }

  private static String platform() {
    String arch =
        switch (System.getProperty("os.arch").toLowerCase(Locale.ROOT)) {
          case "amd64", "x86_64" -> "x64";
          case "arm64", "aarch64" -> "arm64";
          default -> "other";
        };
    return (WINDOWS ? "windows" : System.getProperty("os.name").toLowerCase(Locale.ROOT))
        + "-"
        + arch;
  }

  private record Asset(String url, long bytes, String sha256) {}

  private static JsonObject catalog() throws IOException {
    try (var in =
        new InputStreamReader(
            Objects.requireNonNull(ToolInstaller.class.getResourceAsStream("/tools.json")),
            StandardCharsets.UTF_8)) {
      return JsonParser.parseReader(in).getAsJsonObject().getAsJsonObject(platform());
    }
  }

  private static boolean installed(String filename) {
    String path = System.getenv("PATH");
    if (path == null) return false;
    for (String dir : path.split(Pattern.quote(File.pathSeparator))) {
      if (dir.isBlank()) continue;
      Path candidate = Path.of(dir, filename);
      if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) return true;
    }
    return false;
  }

  // Non-default configuration and manually installed files always take precedence.
  Music prepare(Map<String, String> settings, boolean automatic, YouTubeSession session)
      throws IOException {
    JsonObject assets = automatic ? catalog() : null;
    Map<String, String> paths = new HashMap<>();
    for (String name : List.of("yt-dlp", "ffmpeg", "deno")) {
      if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
      String value = settings.get(name).strip();
      if (!value.isEmpty() && !value.equals(name)) {
        File file = new File(value);
        paths.put(name, file.getParent() == null ? value : file.getAbsolutePath());
        continue;
      }
      Path target = bin.resolve(name + SUFFIX);
      paths.put(name, name);
      if (Files.isRegularFile(target)) {
        paths.put(name, target.toString());
        continue;
      }
      if (!automatic || installed(target.getFileName().toString())) continue;
      if (assets == null || !assets.has(name)) {
        log.warning(
            "Instalación automática de "
                + name
                + " no disponible para "
                + platform()
                + ". Configura su ruta en config.yml.");
        continue;
      }
      progress.accept("Descargando " + name);
      log.info("Descargando " + name + " para " + platform() + "…");
      try {
        install(new Gson().fromJson(assets.get(name), Asset.class), target);
        paths.put(name, target.toString());
        log.info(name + " instalado en " + target);
      } catch (IOException | SecurityException e) {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        log.warning(
            "No se pudo instalar "
                + name
                + ": "
                + e.getMessage()
                + ". Se reintentará al reiniciar Paper.");
      }
    }
    return new Music(paths.get("yt-dlp"), paths.get("ffmpeg"), paths.get("deno"), session);
  }

  private void install(Asset asset, Path target) throws IOException {
    Files.createDirectories(bin);
    if (Files.isSymbolicLink(bin)) throw new IOException("bin es un enlace simbólico");
    Path archive = Files.createTempFile(bin, "download-", ".part");
    try {
      download(asset, archive);
      Path binary = Files.createTempFile(bin, "binary-", ".part");
      try {
        try (InputStream in = new BufferedInputStream(Files.newInputStream(archive))) {
          if (asset.url.endsWith(".zip")) {
            try (ZipInputStream zip = new ZipInputStream(in)) {
              ZipEntry entry;
              while ((entry = zip.getNextEntry()) != null
                  && !entry.getName().equals("deno" + SUFFIX)) zip.closeEntry();
              if (entry == null || entry.isDirectory())
                throw new IOException("Falta Deno en el ZIP");
              copy(zip, binary, MAX_BINARY);
            }
          } else if (asset.url.endsWith(".gz")) {
            try (GZIPInputStream gzip = new GZIPInputStream(in)) {
              copy(gzip, binary, MAX_BINARY);
            }
          } else copy(in, binary, MAX_BINARY);
        }
        if (!WINDOWS && !binary.toFile().setExecutable(true, true))
          throw new IOException("El alojamiento rechazó el permiso de ejecución");
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        Files.move(binary, target);
      } finally {
        Files.deleteIfExists(binary);
      }
    } finally {
      Files.deleteIfExists(archive);
    }
  }

  private static void download(Asset asset, Path dest) throws IOException {
    MessageDigest hash;
    try {
      hash = MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
    HttpURLConnection con = (HttpURLConnection) URI.create(asset.url).toURL().openConnection();
    con.setConnectTimeout(15000);
    con.setReadTimeout(30000);
    con.setInstanceFollowRedirects(true);
    con.setRequestProperty("User-Agent", "ViciontParlante");
    try {
      int code = con.getResponseCode();
      if (code != 200) throw new IOException("GitHub HTTP " + code);
      try (var in = new DigestInputStream(con.getInputStream(), hash)) {
        if (copy(in, dest, asset.bytes) != asset.bytes
            || !HexFormat.of().formatHex(hash.digest()).equals(asset.sha256))
          throw new IOException("Tamaño o SHA-256 incorrecto");
      }
    } finally {
      con.disconnect();
    }
  }

  private static long copy(InputStream in, Path dest, long max) throws IOException {
    long total = 0;
    byte[] buffer = new byte[65536];
    try (OutputStream out = Files.newOutputStream(dest)) {
      for (int n; (n = in.read(buffer)) != -1; ) {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        total += n;
        if (total > max) throw new IOException("Archivo demasiado grande");
        out.write(buffer, 0, n);
      }
    }
    if (total == 0) throw new IOException("Archivo vacío");
    return total;
  }
}
