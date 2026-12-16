package viciont;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.ZipFile;
import org.tukaani.xz.XZInputStream;

/**
 * Obtiene el enlace del audio de un vídeo de YouTube con yt-dlp, como hacen WaterMedia y otros
 * reproductores. Si YouTube pide confirmar que no es un bot, se genera un "po_token" con
 * rustypipe-botguard y se vuelve a intentar.
 *
 * <p>Los dos programas se descargan la primera vez que hacen falta en {@code
 * .minecraft/viciontparlante/bin}, se comprueban con su SHA-256 y solo se ejecutan unos segundos
 * por canción: no quedan procesos abiertos ni se descarga ninguna canción.
 */
final class YtDlp {
  /** Carpeta de trabajo. El mod la cambia a {@code .minecraft/viciontparlante}. */
  static volatile Path home = Path.of(System.getProperty("java.io.tmpdir"), "viciontparlante");

  private static final String LATEST = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/";
  private static final String BOTGUARD =
      "https://codeberg.org/ThetaDev/rustypipe-botguard/releases/download/v0.1.2/rustypipe-botguard-v0.1.2-";
  /** Versión revisada de rustypipe-botguard: el autor no publica sumas, se fijan aquí. */
  private static final Map<String, String[]> BOTGUARD_PINS =
      Map.of(
          "windows-x86_64",
          new String[] {"x86_64-pc-windows-msvc.zip", "edb9e482ca77e3e4ecd4a2d3270f58c9169f03770db1568b3429cc8cf4c4b279"},
          "linux-x86_64",
          new String[] {"x86_64-unknown-linux-gnu.tar.xz", "4f2ec561e8f9fadece7deadc6ce0624fbdedd852222c3eb194c22153b1323129"},
          "linux-aarch64",
          new String[] {"aarch64-unknown-linux-gnu.tar.xz", "4d038857374a69aea9be8ded981d93a776dc88d4e254f5c6d292746099abf69a"},
          "macos-x86_64",
          new String[] {"x86_64-apple-darwin.tar.xz", "8cfb319de5498dee5fb9ce5c88587e7bacab59e0550a38c9ad52dae840249cef"},
          "macos-aarch64",
          new String[] {"aarch64-apple-darwin.tar.xz", "472905be9612edec129690d62d4db0321d1f30a548e59f68f89b7374fad9606e"});
  private static final long MAX_DOWNLOAD = 200L << 20;
  private static final String CLIENT_VERSION = "2.20250601.01.00";

  private final HttpClient http;
  /** Como mucho dos yt-dlp a la vez: cada uno usa ~75 MB durante un par de segundos. */
  private final Semaphore runs = new Semaphore(2);
  private final Object installLock = new Object();
  private final Object mintLock = new Object();
  private Path ytdlp, botguard;
  private boolean ytdlpChecked;
  private volatile boolean ipv4;
  /** En esta red YouTube pide po_token: se salta el primer intento sin él. */
  private volatile boolean tokenNeeded;
  /** visitorData y po_token se reutilizan un rato: generar uno cuesta ~1 s y ~75 MB. */
  private volatile String[] pass;
  private volatile long passUntil;

  YtDlp(HttpClient http) {
    this.http = http;
  }

  record Stream(String url, long expires) {}

  /** Enlace directo al mejor audio del vídeo. Bloquea varios segundos. */
  Stream audio(String id) throws Exception {
    String url = "https://www.youtube.com/watch?v=" + id;
    List<String> args = new ArrayList<>();
    if (ipv4) args.add("--force-ipv4");
    if (!tokenNeeded) {
      try {
        return parse(run(url, args));
      } catch (IOException e) {
        if (!botCheck(e)) throw e;
        tokenNeeded = true;
      }
    }
    // YouTube pide confirmar que no es un bot: po_token ligado a un visitorData.
    String[] pass = pass(false);
    try {
      return parse(run(url, withToken(args, pass)));
    } catch (IOException e) {
      if (!botCheck(e)) throw e;
    }
    // Token caducado o red marcada: uno nuevo, y si sigue fallando, por IPv4.
    pass = pass(true);
    try {
      return parse(run(url, withToken(args, pass)));
    } catch (IOException e) {
      if (!botCheck(e) || ipv4) throw e;
      args.addFirst("--force-ipv4");
      Stream stream = parse(run(url, withToken(args, pass)));
      ipv4 = true;
      return stream;
    }
  }

  private String[] pass(boolean fresh) throws Exception {
    synchronized (mintLock) {
      if (fresh || pass == null || System.currentTimeMillis() > passUntil) {
        String visitor = visitorData();
        pass = new String[] {visitor, mint(visitor)};
        passUntil = System.currentTimeMillis() + TimeUnit.HOURS.toMillis(2);
      }
      return pass;
    }
  }

  private static List<String> withToken(List<String> args, String[] pass) {
    String token = pass[1];
    List<String> out = new ArrayList<>(args);
    out.add("--extractor-args");
    out.add(
        "youtube:po_token=web.gvs+" + token + ",web_safari.gvs+" + token + ",mweb.gvs+" + token
            + ",tv.gvs+" + token + ";visitor_data=" + pass[0] + ";player_skip=webpage,configs");
    return out;
  }

  private static boolean botCheck(IOException e) {
    String text = Objects.toString(e.getMessage(), "").toLowerCase(Locale.ROOT);
    return text.contains("not a bot") || text.contains("sign in to confirm") || text.contains("po_token");
  }

  private static Stream parse(String stdout) throws IOException {
    for (String line : stdout.split("\\R")) {
      line = line.strip();
      if (line.startsWith("https://")) {
        long expires = System.currentTimeMillis() + TimeUnit.HOURS.toMillis(3);
        var m = java.util.regex.Pattern.compile("[?&/]expire[=/](\\d{9,11})").matcher(line);
        if (m.find())
          expires = Math.min(expires, Long.parseLong(m.group(1)) * 1000 - TimeUnit.MINUTES.toMillis(10));
        return new Stream(line, expires);
      }
    }
    throw new IOException("yt-dlp no devolvió audio");
  }

  private String run(String url, List<String> extra) throws Exception {
    Path exe = ytdlp();
    List<String> command = new ArrayList<>();
    command.add(exe.toString());
    command.addAll(
        List.of(
            "--ignore-config", "--no-warnings", "--no-progress", "--no-playlist",
            "--cache-dir", dir("cache").toString(),
            "--socket-timeout", "15", "--retries", "2",
            "-f", "bestaudio[acodec=opus]/bestaudio[ext=m4a]/bestaudio",
            "-g"));
    command.addAll(extra);
    command.add(url);
    runs.acquire();
    try {
      return exec(command, 90);
    } finally {
      runs.release();
    }
  }

  private String visitorData() throws Exception {
    String body =
        "{\"context\":{\"client\":{\"clientName\":\"WEB\",\"clientVersion\":\"" + CLIENT_VERSION
            + "\",\"hl\":\"en\",\"gl\":\"US\"}}}";
    var request =
        HttpRequest.newBuilder(URI.create("https://www.youtube.com/youtubei/v1/visitor_id?prettyPrint=false"))
            .timeout(Duration.ofSeconds(15))
            .header("Content-Type", "application/json")
            .header("X-YouTube-Client-Name", "1")
            .header("X-YouTube-Client-Version", CLIENT_VERSION)
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
    var response = http.send(request, HttpResponse.BodyHandlers.ofString());
    if (response.statusCode() != 200) throw new IOException("YouTube respondió HTTP " + response.statusCode());
    JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
    String visitor = json.getAsJsonObject("responseContext").get("visitorData").getAsString();
    if (visitor.isBlank()) throw new IOException("YouTube no dio visitorData");
    return visitor;
  }

  private String mint(String visitor) throws Exception {
    Path exe = botguard();
    String out =
        exec(List.of(exe.toString(), "--snapshot-file", dir("cache").resolve("botguard.bin").toString(), "--", visitor), 60);
    for (String line : out.split("\\R"))
      if (!line.isBlank()) return line.strip().split("\\s+")[0];
    throw new IOException("No se pudo generar el po_token");
  }

  // ---------------------------------------------------------------- procesos

  private static String exec(List<String> command, int timeoutSeconds) throws Exception {
    Process process = new ProcessBuilder(command).start();
    try {
      process.getOutputStream().close();
      var out = CompletableFuture.supplyAsync(() -> readAll(process.getInputStream()));
      var err = CompletableFuture.supplyAsync(() -> readAll(process.getErrorStream()));
      if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS))
        throw new TimeoutException("yt-dlp tardó demasiado");
      String error = err.get(5, TimeUnit.SECONDS);
      if (process.exitValue() != 0) {
        String last = "";
        for (String line : error.split("\\R")) if (!line.isBlank()) last = line.strip();
        throw new IOException(last.isEmpty() ? "yt-dlp terminó con código " + process.exitValue() : last);
      }
      return out.get(5, TimeUnit.SECONDS);
    } finally {
      // Nunca queda un proceso vivo: si se cancela o tarda demasiado, se mata con sus hijos.
      if (process.isAlive()) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
      }
    }
  }

  private static String readAll(InputStream in) {
    try (in) {
      byte[] data = in.readNBytes(1 << 20);
      in.transferTo(java.io.OutputStream.nullOutputStream());
      return new String(data, StandardCharsets.UTF_8);
    } catch (IOException e) {
      return "";
    }
  }

  // ---------------------------------------------------------------- instalación

  private static Path dir(String name) throws IOException {
    return Files.createDirectories(home.resolve(name));
  }

  private static String os() {
    String name = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
    if (name.contains("win")) return "windows";
    if (name.contains("mac") || name.contains("darwin")) return "macos";
    return "linux";
  }

  private static String arch() {
    String a = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
    if (a.equals("aarch64") || a.equals("arm64")) return "aarch64";
    if (a.equals("x86") || a.equals("i386") || a.equals("i686")) return "x86";
    return "x86_64";
  }

  private static String ytdlpAsset() throws IOException {
    String os = os(), arch = arch();
    return switch (os) {
      case "windows" -> arch.equals("aarch64") ? "yt-dlp_arm64.exe" : arch.equals("x86") ? "yt-dlp_x86.exe" : "yt-dlp.exe";
      case "macos" -> "yt-dlp_macos";
      default -> {
        if (arch.equals("x86")) throw new IOException("Sistema no compatible con yt-dlp");
        yield arch.equals("aarch64") ? "yt-dlp_linux_aarch64" : "yt-dlp_linux";
      }
    };
  }

  /** yt-dlp actualizado: se comprueba la última versión una vez por partida. */
  private Path ytdlp() throws Exception {
    synchronized (installLock) {
      if (ytdlp != null && ytdlpChecked) return ytdlp;
      String asset = ytdlpAsset();
      Path target = dir("bin").resolve(asset);
      try {
        String sums = new String(download(LATEST + "SHA2-256SUMS", 1 << 16), StandardCharsets.UTF_8);
        String expected = null;
        for (String line : sums.split("\\R")) {
          String[] parts = line.strip().split("\\s+\\*?");
          if (parts.length == 2 && parts[1].equals(asset)) expected = parts[0].toLowerCase(Locale.ROOT);
        }
        if (expected == null || !expected.matches("[0-9a-f]{64}"))
          throw new IOException("yt-dlp no publicó la suma de " + asset);
        if (!Files.isRegularFile(target) || !expected.equals(sha256(Files.readAllBytes(target)))) {
          byte[] data = download(LATEST + asset, MAX_DOWNLOAD);
          if (!expected.equals(sha256(data))) throw new IOException("La descarga de yt-dlp no coincide con su suma");
          install(data, target);
        }
        ytdlpChecked = true;
      } catch (Exception e) {
        // Sin conexión con GitHub: se usa la copia que ya había, si existe.
        if (!Files.isRegularFile(target)) throw e;
      }
      ytdlp = target;
      return target;
    }
  }

  private Path botguard() throws Exception {
    synchronized (installLock) {
      if (botguard != null) return botguard;
      String[] pin = BOTGUARD_PINS.get(os() + "-" + arch());
      if (pin == null) throw new IOException("Sistema no compatible con el verificador de YouTube");
      String name = os().equals("windows") ? "rustypipe-botguard.exe" : "rustypipe-botguard";
      Path target = dir("bin").resolve(name);
      Path stamp = dir("bin").resolve(name + ".sha256");
      if (!Files.isRegularFile(target)
          || !Files.isRegularFile(stamp)
          || !Files.readString(stamp).strip().equals(pin[1] + " " + sha256(Files.readAllBytes(target)))) {
        byte[] archive = download(BOTGUARD + pin[0], MAX_DOWNLOAD);
        if (!pin[1].equals(sha256(archive)))
          throw new IOException("La descarga del verificador de YouTube no coincide con su suma");
        byte[] exe = pin[0].endsWith(".zip") ? unzip(archive, name) : untarXz(archive, name);
        install(exe, target);
        Files.writeString(stamp, pin[1] + " " + sha256(exe));
      }
      botguard = target;
      return target;
    }
  }

  private static void install(byte[] data, Path target) throws IOException {
    Path temp = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".part");
    try {
      Files.write(temp, data);
      temp.toFile().setExecutable(true, true);
      Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    } finally {
      Files.deleteIfExists(temp);
    }
    target.toFile().setExecutable(true, true);
  }

  private byte[] download(String url, long max) throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofMinutes(3))
            .header("User-Agent", "ViciontParlante")
            .GET()
            .build();
    var response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
    try (InputStream body = response.body()) {
      if (response.statusCode() != 200)
        throw new IOException(request.uri().getHost() + " respondió HTTP " + response.statusCode());
      byte[] data = body.readNBytes((int) Math.min(Integer.MAX_VALUE - 8, max + 1));
      if (data.length > max) throw new IOException("Descarga demasiado grande");
      return data;
    }
  }

  static String sha256(byte[] data) throws Exception {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
  }

  private static byte[] unzip(byte[] archive, String name) throws IOException {
    Path temp = Files.createTempFile("viciontparlante", ".zip");
    try {
      Files.write(temp, archive);
      try (ZipFile zip = new ZipFile(temp.toFile())) {
        var entry = zip.stream().filter(e -> !e.isDirectory() && Path.of(e.getName()).getFileName().toString().equals(name)).findFirst();
        if (entry.isEmpty()) throw new IOException("El archivo no contiene " + name);
        try (InputStream in = zip.getInputStream(entry.get())) {
          return in.readNBytes((int) MAX_DOWNLOAD);
        }
      }
    } finally {
      Files.deleteIfExists(temp);
    }
  }

  /** Lee un .tar.xz y devuelve el archivo llamado {@code name} (formato ustar sencillo). */
  private static byte[] untarXz(byte[] archive, String name) throws IOException {
    try (InputStream in = new XZInputStream(new java.io.ByteArrayInputStream(archive), 64 << 10)) {
      byte[] header = new byte[512];
      while (in.readNBytes(header, 0, 512) == 512) {
        if (header[0] == 0) break;
        String entry = new String(header, 0, 100, StandardCharsets.US_ASCII).replaceAll("\0.*$", "");
        String prefix = new String(header, 345, 155, StandardCharsets.US_ASCII).replaceAll("\0.*$", "");
        if (!prefix.isEmpty()) entry = prefix + "/" + entry;
        String octal = new String(header, 124, 12, StandardCharsets.US_ASCII).replaceAll("[\0 ]", "");
        long size = octal.isEmpty() ? 0 : Long.parseLong(octal, 8);
        if (size < 0 || size > MAX_DOWNLOAD) throw new IOException("Archivo dañado");
        byte type = header[156];
        boolean file = type == 0 || type == '0';
        String base = entry.isEmpty() ? "" : Path.of(entry).getFileName().toString();
        if (file && base.equals(name)) {
          byte[] data = in.readNBytes((int) size);
          if (data.length != size) throw new IOException("Archivo incompleto");
          return data;
        }
        long skip = (size + 511) / 512 * 512;
        in.skipNBytes(skip);
      }
    }
    throw new IOException("El archivo no contiene " + name);
  }
}
