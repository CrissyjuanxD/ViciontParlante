package viciont;

import com.google.gson.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;
import javax.imageio.ImageIO;

final class Music {
  record Track(String title, String artist, int seconds, String video, String image) {}

  private final String yt, ff, deno;
  private final YouTubeSession session;
  private static final String FIELDS = "%(.{id,title,artist,channel,uploader,duration})j";
  private static final int MAX = 100;
  private final HttpClient http =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(7)).build();

  Music(String yt, String ff, String deno, YouTubeSession session) {
    this.session = session;
    this.yt = yt;
    this.ff = ff;
    this.deno = deno;
  }

  private ProcessBuilder downloader(String... args) {
    String runtime = deno.equals("deno") ? "deno" : "deno:" + deno;
    List<String> cmd =
        new ArrayList<>(
            List.of(yt, "--ignore-config", "--encoding", "utf-8", "--js-runtimes", runtime));
    if (new File(ff).isAbsolute()) cmd.addAll(List.of("--ffmpeg-location", ff));
    cmd.addAll(List.of(args));
    return new ProcessBuilder(cmd);
  }

  record Diagnostic(String tool, String error) {
    String message() {
      return tool + " " + (error == null ? "§aOK" : "§c" + error);
    }
  }

  List<Diagnostic> diagnostics() {
    return List.of(
        check("yt-dlp", yt, "--version"),
        check("FFmpeg", ff, "-version"),
        check("Deno", deno, "--version"),
        session.diagnostic());
  }

  private static Diagnostic check(String name, String path, String arg) {
    Process process = null;
    String prefix = name + " (" + path + ")";
    try {
      process =
          new ProcessBuilder(path, arg)
              .redirectOutput(ProcessBuilder.Redirect.DISCARD)
              .redirectError(ProcessBuilder.Redirect.DISCARD)
              .start();
      if (!process.waitFor(10, TimeUnit.SECONDS)) return new Diagnostic(prefix, "Tiempo agotado");
      return new Diagnostic(
          prefix, process.exitValue() == 0 ? null : "Error " + process.exitValue());
    } catch (IOException | SecurityException e) {
      return new Diagnostic(prefix, e.toString());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return new Diagnostic(prefix, "Interrumpido");
    } finally {
      if (process != null && process.isAlive()) process.destroyForcibly();
    }
  }

  static String text(JsonObject o, String k) {
    return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : "";
  }

  static String cut(String s) {
    String value = s.replaceAll("[\\p{Cntrl}§]", "").strip();
    return value.substring(0, Math.min(80, value.length()));
  }

  private static int number(JsonObject o, String key) {
    try {
      return Math.max(0, o.get(key).getAsInt());
    } catch (Exception e) {
      return 0;
    }
  }

  private static String youtube(String id) {
    if (!id.matches("[a-zA-Z0-9_-]{11}")) throw new IllegalArgumentException();
    return "https://www.youtube.com/watch?v=" + id;
  }

  private static String query(URI uri, String key) {
    for (String arg : Objects.toString(uri.getRawQuery(), "").split("&"))
      if (arg.startsWith(key + "=")) return arg.substring(key.length() + 1);
    return "";
  }

  List<Track> load(String input) throws Exception {
    URI uri = URI.create(input.strip());
    if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null)
      throw new IllegalArgumentException();
    String host = uri.getHost().toLowerCase(Locale.ROOT);
    String path = uri.getPath();
    if (host.equals("open.spotify.com")) {
      Matcher m =
          Pattern.compile("/(?:intl-[a-z-]+/)?(track|playlist)/([a-zA-Z0-9]{22})/?").matcher(path);
      if (!m.matches()) throw new IllegalArgumentException();
      return spotify(m.group(1), m.group(2));
    }
    if (!Set.of("www.youtube.com", "youtube.com", "music.youtube.com", "m.youtube.com", "youtu.be")
        .contains(host)) throw new IllegalArgumentException();
    String list = query(uri, "list");
    if (list.matches("[a-zA-Z0-9_-]{2,100}"))
      return videos("https://www.youtube.com/playlist?list=" + list);
    String id =
        host.equals("youtu.be")
            ? path.replaceFirst("^/", "")
            : path.startsWith("/shorts/") ? path.substring(8) : query(uri, "v");
    if (!id.matches("[a-zA-Z0-9_-]{11}")) throw new IllegalArgumentException();
    return List.of(new Track("Vídeo de YouTube", "", 0, id, ""));
  }

  private byte[] get(String url, int max) throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(12))
            .header("User-Agent", "Mozilla/5.0")
            .GET()
            .build();
    var r = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
    if (r.statusCode() != 200)
      throw new PlaybackError(
          "HTTP " + r.statusCode(), request.uri().getHost() + " HTTP " + r.statusCode(), false);
    if (r.body().length > max) throw new IOException("Respuesta demasiado grande");
    return r.body();
  }

  private List<Track> spotify(String type, String id) throws Exception {
    String html =
        new String(
            get("https://open.spotify.com/embed/" + type + "/" + id, 4000000),
            StandardCharsets.UTF_8);
    Matcher m =
        Pattern.compile("<script[^>]*id=\"__NEXT_DATA__\"[^>]*>(.*?)</script>", Pattern.DOTALL)
            .matcher(html);
    if (!m.find()) throw new IOException("Spotify no publicó metadatos");
    JsonObject entity = JsonParser.parseString(m.group(1)).getAsJsonObject();
    for (String k : List.of("props", "pageProps", "state", "data", "entity"))
      entity = entity.getAsJsonObject(k);
    List<Track> result = new ArrayList<>();
    JsonArray songs = new JsonArray();
    if (type.equals("track")) songs.add(entity);
    else songs = entity.getAsJsonArray("trackList");
    for (JsonElement el : songs) {
      JsonObject o = el.getAsJsonObject();
      String title = text(o, "title");
      if (title.isBlank()) title = text(o, "name");
      String artist = text(o, "subtitle");
      if (artist.isBlank() && o.has("artists") && o.get("artists").isJsonArray())
        for (JsonElement a : o.getAsJsonArray("artists"))
          artist += (artist.isEmpty() ? "" : ", ") + text(a.getAsJsonObject(), "name");
      String image = "";
      if (o.has("visualIdentity") && o.get("visualIdentity").isJsonObject()) {
        var sources = o.getAsJsonObject("visualIdentity").get("image");
        if (sources != null && sources.isJsonArray() && !sources.getAsJsonArray().isEmpty())
          image = text(sources.getAsJsonArray().get(0).getAsJsonObject(), "url");
      }
      if (!title.isBlank())
        result.add(new Track(cut(title), cut(artist), number(o, "duration") / 1000, "", image));
      if (result.size() >= MAX) break;
    }
    return result;
  }

  private static Track metadata(JsonObject o) {
    String id = text(o, "id"), title = text(o, "title"), artist = text(o, "artist");
    if (!id.matches("[a-zA-Z0-9_-]{11}")
        || title.isBlank()
        || title.startsWith("[Private")
        || title.startsWith("[Deleted")) return null;
    if (artist.isBlank()) artist = text(o, "channel");
    if (artist.isBlank()) artist = text(o, "uploader");
    return new Track(cut(title), cut(artist), number(o, "duration"), id, "");
  }

  // Solo las listas y las búsquedas necesitan una consulta antes de la reproducción.
  private List<Track> videos(String source) throws Exception {
    boolean search = source.startsWith("ytsearch");
    String stage = search ? "Búsqueda de YouTube" : "Lista de YouTube";
    Process process =
        session
            .start(
                downloader(
                    "--flat-playlist",
                    "--playlist-end",
                    "" + MAX,
                    "--socket-timeout",
                    "10",
                    "--retries",
                    "1",
                    "--print",
                    FIELDS,
                    "--",
                    source))
            .getFirst();
    var errors = new PlaybackError.Errors(process);
    try {
      var output = new FutureTask<>(() -> process.getInputStream().readNBytes(12000000));
      Thread.ofPlatform().daemon().name("Parlante-lista").start(output);
      byte[] raw = output.get(45, TimeUnit.SECONDS);
      if (raw.length == 12000000)
        throw new PlaybackError("Lista demasiado larga", stage + " excedió el límite", false);
      if (!process.waitFor(3, TimeUnit.SECONDS)) throw new TimeoutException();
      List<Track> result = new ArrayList<>();
      for (String line : new String(raw, StandardCharsets.UTF_8).lines().toList()) {
        if (line.isBlank()) continue;
        Track track = metadata(JsonParser.parseString(line).getAsJsonObject());
        if (track != null) result.add(track);
      }
      if (result.isEmpty()) {
        if (process.exitValue() != 0)
          throw PlaybackError.process(stage, process.exitValue(), errors.finish());
        if (search)
          throw new PlaybackError("Sin coincidencias", stage + " sin resultados públicos", true);
      }
      return result;
    } catch (TimeoutException e) {
      throw new PlaybackError("Tiempo agotado", stage + " agotó el tiempo de espera", false);
    } finally {
      terminate(process);
    }
  }

  private List<Track> candidates(Track t) throws Exception {
    if (!t.video.isEmpty()) return List.of(t);
    List<Track> hits = videos("ytsearch3:" + t.title + " " + t.artist + " official audio");
    // Priorizar versiones de duración parecida y evitar saltar a mezclas largas.
    if (t.seconds > 0)
      hits.sort(
          Comparator.comparingInt(
              v -> v.seconds > 0 ? Math.abs(v.seconds - t.seconds) : Integer.MAX_VALUE));
    List<Track> result = new ArrayList<>();
    for (Track v : hits) {
      if (!result.isEmpty()
          && t.seconds > 0
          && v.seconds > 0
          && Math.abs(v.seconds - t.seconds) > Math.max(20, t.seconds / 5)) continue;
      result.add(
          new Track(t.title, t.artist, v.seconds > 0 ? v.seconds : t.seconds, v.video, t.image));
    }
    return result;
  }

  private static void terminate(Process process) {
    if (process.isAlive()) {
      process.descendants().forEach(ProcessHandle::destroyForcibly);
      process.destroyForcibly();
    }
  }

  String cover(Track t) throws Exception {
    String url =
        t.image.matches("https://i\\.scdn\\.co/image/[0-9a-f]+")
            ? t.image
            : "https://i.ytimg.com/vi/" + t.video + "/hqdefault.jpg";
    var src = ImageIO.read(new ByteArrayInputStream(get(url, 2000000)));
    int w = src.getWidth(), h = src.getHeight(), r = Math.min(w, h) / 2;
    var img = new BufferedImage(72, 72, BufferedImage.TYPE_INT_RGB);
    var g = img.createGraphics();
    g.drawImage(src, 0, 0, 72, 72, w / 2 - r, h / 2 - r, w / 2 + r, h / 2 + r, null);
    g.dispose();
    var out = new ByteArrayOutputStream();
    ImageIO.write(img, "png", out);
    return Base64.getEncoder().encodeToString(out.toByteArray());
  }

  // 50 ms de PCM mono a 24 kHz. La cola acotada frena la descarga al pausar.
  final class Stream implements AutoCloseable {
    final BlockingQueue<byte[]> frames = new ArrayBlockingQueue<>(40);
    volatile boolean ended, closed;
    volatile PlaybackError failure;
    private volatile List<Process> processes = List.of();

    Track start(Track input, int offset) throws Exception {
      List<Track> options = candidates(input);
      for (int i = 0; i < options.size(); i++) {
        if (closed || Thread.currentThread().isInterrupted()) throw new InterruptedException();
        try {
          return open(options.get(i), offset);
        } catch (PlaybackError e) {
          if (!e.retryTrack || i + 1 == options.size()) throw e;
        }
      }
      throw new PlaybackError("Sin coincidencias", "No se encontraron vídeos", true);
    }

    private Track open(Track track, int offset) throws Exception {
      // Una sola extracción por vídeo. Los metadatos no se mezclan con los bytes de audio.
      Path info = track.seconds == 0 ? Files.createTempFile("viciont-track-", ".json") : null;
      boolean started = false;
      try {
        var source =
            downloader(
                "--no-playlist",
                "--no-progress",
                "--no-simulate",
                "--socket-timeout",
                "12",
                "--retries",
                "1",
                "-f",
                "bestaudio[ext=webm]/bestaudio/best",
                "-o",
                "-");
        if (info != null)
          source
              .command()
              .addAll(
                  List.of(
                      "--print-to-file",
                      "before_dl:" + FIELDS,
                      info.toAbsolutePath().toString().replace("%", "%%")));
        source.command().addAll(List.of("--", youtube(track.video)));
        var audio =
            new ProcessBuilder(
                ff,
                "-nostdin",
                "-loglevel",
                "error",
                "-protocol_whitelist",
                "pipe",
                "-i",
                "pipe:0",
                "-ss",
                "" + offset,
                "-vn",
                "-ac",
                "1",
                "-ar",
                "24000",
                "-f",
                "s16le",
                "pipe:1");
        processes = session.start(source, audio);
        if (closed) throw new InterruptedException();
        var ytErrors = new PlaybackError.Errors(processes.getFirst());
        var ffErrors = new PlaybackError.Errors(processes.getLast());
        InputStream in = processes.getLast().getInputStream();
        byte[] first = in.readNBytes(2400);
        if (first.length == 0) {
          checkExit(ytErrors, ffErrors);
          throw new PlaybackError("Sin audio", "FFmpeg terminó sin generar audio", true);
        }
        Track song = track;
        if (info != null) {
          try {
            Track data = metadata(JsonParser.parseString(Files.readString(info)).getAsJsonObject());
            if (data != null && data.video.equals(track.video)) song = data;
          } catch (IOException | RuntimeException ignored) {
            // Un título ausente no impide escuchar el audio.
          }
        }
        if (closed) throw new InterruptedException();
        frames.add(first);
        Thread.ofPlatform()
            .daemon()
            .name("Parlante-audio")
            .start(() -> pump(in, ytErrors, ffErrors));
        started = true;
        return song;
      } finally {
        if (!started) processes.forEach(Music::terminate);
        if (info != null)
          try {
            Files.deleteIfExists(info);
          } catch (IOException ignored) {
          }
      }
    }

    private void checkExit(PlaybackError.Errors ytErrors, PlaybackError.Errors ffErrors)
        throws InterruptedException, PlaybackError {
      Process ffmpeg = processes.getLast(), source = processes.getFirst();
      if (!ffmpeg.waitFor(3, TimeUnit.SECONDS))
        throw new PlaybackError("Tiempo agotado", "FFmpeg no terminó", false);
      int ffCode = ffmpeg.exitValue();
      if (!source.waitFor(3, TimeUnit.SECONDS)) {
        if (ffCode != 0) throw PlaybackError.process("FFmpeg", ffCode, ffErrors.finish());
        throw new PlaybackError("Tiempo agotado", "yt-dlp no terminó", false);
      }
      String ytDetail = ytErrors.finish();
      if (source.exitValue() != 0
          && !(ffCode != 0 && ytDetail.toLowerCase(Locale.ROOT).contains("broken pipe")))
        throw PlaybackError.process("YouTube / yt-dlp", source.exitValue(), ytDetail);
      if (ffCode != 0) throw PlaybackError.process("FFmpeg", ffCode, ffErrors.finish());
    }

    private void pump(
        InputStream in, PlaybackError.Errors ytErrors, PlaybackError.Errors ffErrors) {
      try (in) {
        while (!closed) {
          byte[] data = in.readNBytes(2400);
          if (data.length == 0) break;
          while (!closed && !frames.offer(data, 200, TimeUnit.MILLISECONDS)) {}
        }
        if (!closed) checkExit(ytErrors, ffErrors);
      } catch (PlaybackError e) {
        failure = e;
      } catch (Exception e) {
        if (!closed)
          failure =
              new PlaybackError(
                  "Audio interrumpido", "Lectura de audio: " + e.getClass().getSimpleName(), false);
      } finally {
        ended = true;
        close();
      }
    }

    public void close() {
      closed = true;
      processes.forEach(Music::terminate);
    }
  }
}
