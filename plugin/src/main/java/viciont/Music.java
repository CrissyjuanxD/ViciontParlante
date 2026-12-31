package viciont;

import com.google.gson.*;
import com.sedmelluq.discord.lavaplayer.format.Pcm16AudioDataFormat;
import com.sedmelluq.discord.lavaplayer.player.*;
import com.sedmelluq.discord.lavaplayer.player.event.AudioEventAdapter;
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.track.*;
import com.sedmelluq.discord.lavaplayer.track.playback.AudioFrame;
import dev.lavalink.youtube.YoutubeAudioSourceManager;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.*;
import javax.imageio.ImageIO;

final class Music implements AutoCloseable {
  // Una pista de Spotify todavía no resuelta no tiene prototipo de YouTube.
  record Track(String title, String artist, int seconds, AudioTrack video, String image) {}

  private static final int MAX = 100;
  private static final Set<String> YOUTUBE =
      Set.of("www.youtube.com", "youtube.com", "music.youtube.com", "m.youtube.com", "youtu.be");
  private static final Pcm16AudioDataFormat PCM = new Pcm16AudioDataFormat(2, 24000, 1200, false);
  private final DefaultAudioPlayerManager manager = new DefaultAudioPlayerManager();
  private final HttpClient http =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(7)).build();

  Music() {
    // El mod espera 50 ms de PCM mono en little endian en cada tick de Paper. A LavaPlayer se le pide
    // en estéreo: en mono, al empezar o saltar a un segundo cae en el doble.
    manager.getConfiguration().setOutputFormat(PCM);
    manager.setUseSeekGhosting(false);
    manager.setFrameBufferDuration(2000);
    manager.setPlayerCleanupThreshold(TimeUnit.MINUTES.toMillis(12));
    var youtube = new YoutubeAudioSourceManager();
    youtube.setPlaylistPageCount(1);
    youtube
        .getHttpInterfaceManager()
        .configureRequests(
            config ->
                org.apache.http.client.config.RequestConfig.copy(config)
                    .setConnectTimeout(7000)
                    .setConnectionRequestTimeout(7000)
                    .setSocketTimeout(12000)
                    .build());
    // Solo YouTube. Nunca registrar fuentes de archivos locales ni URLs arbitrarias.
    manager.registerSourceManager(youtube);
  }

  @Override
  public void close() {
    manager.shutdown();
    http.shutdownNow();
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

  /** El enlace de una sola canción, sin la lista de la que venga; null si no es de una canción. */
  static String single(String input) {
    try {
      URI uri = URI.create(input.strip());
      if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) return null;
      String host = uri.getHost().toLowerCase(Locale.ROOT);
      String path = uri.getPath();
      if (host.equals("open.spotify.com")) {
        Matcher m = Pattern.compile("/(?:intl-[a-z-]+/)?track/([a-zA-Z0-9]{22})/?").matcher(path);
        return m.matches() ? "https://open.spotify.com/track/" + m.group(1) : null;
      }
      if (!YOUTUBE.contains(host)) return null;
      return youtube(video(host, path, uri));
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  private static String video(String host, String path, URI uri) {
    return host.equals("youtu.be")
        ? path.replaceFirst("^/", "")
        : path.startsWith("/shorts/") ? path.substring(8) : query(uri, "v");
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
    if (!YOUTUBE.contains(host)) throw new IllegalArgumentException();
    String list = query(uri, "list");
    if (list.matches("[a-zA-Z0-9_-]{2,100}"))
      return videos("https://www.youtube.com/playlist?list=" + list);
    return videos(youtube(video(host, path, uri)));
  }

  private byte[] get(String url, int max) throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(12))
            .header("User-Agent", "Mozilla/5.0")
            .GET()
            .build();
    var r = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
    try (var body = r.body()) {
      if (r.statusCode() != 200)
        throw new PlaybackError(
            "HTTP " + r.statusCode(), request.uri().getHost() + " HTTP " + r.statusCode(), false);
      byte[] data = body.readNBytes(max + 1);
      if (data.length > max) throw new IOException("Respuesta demasiado grande");
      return data;
    }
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
        result.add(new Track(cut(title), cut(artist), number(o, "duration") / 1000, null, image));
      if (result.size() >= MAX) break;
    }
    return result;
  }

  // Solo se llama desde los workers. El gestor está limitado a youtube-source.
  private List<Track> videos(String source) throws PlaybackError {
    AudioItem item;
    try {
      item = manager.loadItemSync(source);
    } catch (RuntimeException | LinkageError e) {
      throw PlaybackError.youtube(e);
    }
    List<AudioTrack> tracks =
        item instanceof AudioPlaylist list
            ? list.getTracks()
            : item instanceof AudioTrack t ? List.of(t) : List.of();
    List<Track> result = new ArrayList<>();
    for (var audio : tracks) {
      var info = audio.getInfo();
      if (info.isStream || info.identifier == null || !info.identifier.matches("[a-zA-Z0-9_-]{11}"))
        continue;
      String title = Objects.toString(info.title, "");
      if (title.isBlank() || title.startsWith("[Private") || title.startsWith("[Deleted")) continue;
      long length = audio.getDuration();
      int seconds =
          length > 0 && length != Long.MAX_VALUE
              ? (int) Math.min(length / 1000, Integer.MAX_VALUE / 20)
              : 0;
      result.add(new Track(cut(title), cut(Objects.toString(info.author, "")), seconds, audio, ""));
      if (result.size() == MAX) break;
    }
    if (result.isEmpty() && source.startsWith("ytsearch:"))
      throw new PlaybackError(
          "Sin coincidencias", "YouTube no encontró la canción de Spotify", true);
    if (result.isEmpty() && source.contains("/watch?"))
      throw new PlaybackError(
          "Vídeo no disponible", "YouTube no devolvió una pista reproducible", true);
    return result;
  }

  private List<Track> candidates(Track t) throws Exception {
    if (t.video != null) return List.of(t);
    List<Track> hits = videos("ytsearch:" + t.title + " " + t.artist + " official audio");
    if (hits.size() > 3) hits = new ArrayList<>(hits.subList(0, 3));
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

  String cover(Track t) throws Exception {
    String url =
        t.image.matches("https://i\\.scdn\\.co/image/[0-9a-f]+")
            ? t.image
            : "https://i.ytimg.com/vi/" + t.video.getIdentifier() + "/hqdefault.jpg";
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

  private static byte[] mono(byte[] stereo) {
    byte[] pcm = new byte[stereo.length / 2];
    for (int i = 0; i + 3 < stereo.length; i += 4) {
      int left = (stereo[i] & 255) + (stereo[i + 1] << 8);
      int right = (stereo[i + 2] & 255) + (stereo[i + 3] << 8);
      int both = (left + right) / 2;
      pcm[i / 2] = (byte) both;
      pcm[i / 2 + 1] = (byte) (both >> 8);
    }
    return pcm;
  }

  private final class Playback extends AudioEventAdapter {
    final AudioPlayer player = manager.createPlayer();
    volatile PlaybackError failure;
    volatile boolean ended;
    byte[] first;

    Playback() {
      player.addListener(this);
    }

    @Override
    public void onTrackException(AudioPlayer player, AudioTrack track, FriendlyException e) {
      failure = PlaybackError.youtube(e);
    }

    @Override
    public void onTrackEnd(AudioPlayer player, AudioTrack track, AudioTrackEndReason reason) {
      if (reason == AudioTrackEndReason.LOAD_FAILED && failure == null)
        failure =
            new PlaybackError("Fallo al reproducir", "LavaPlayer no pudo iniciar la pista", true);
      ended = true;
    }

    byte[] poll() {
      if (first != null) {
        byte[] pcm = first;
        first = null;
        return pcm;
      }
      AudioFrame frame = player.provide();
      return frame == null ? null : mono(frame.getData());
    }
  }

  final class Stream implements AutoCloseable {
    private volatile Playback active;
    private volatile boolean ready, closed;

    Track start(Track input, double offset) throws Exception {
      var options = candidates(input);
      for (int i = 0; i < options.size(); i++) {
        if (closed || Thread.currentThread().isInterrupted()) throw new InterruptedException();
        Track song = options.get(i);
        Playback attempt = new Playback();
        active = attempt;
        try {
          AudioTrack track = song.video.makeClone();
          if (offset > 0 && track.isSeekable()) track.setPosition(Math.round(offset * 1000));
          if (closed) throw new InterruptedException();
          attempt.player.playTrack(track);
          // Confirma que llegó audio antes de fijar una coincidencia de Spotify.
          long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
          while (!closed) {
            if (attempt.failure != null) throw attempt.failure;
            byte[] first = attempt.poll();
            if (first != null) {
              attempt.first = first;
              ready = true;
              return song;
            }
            if (attempt.failure != null) throw attempt.failure;
            if (attempt.ended)
              throw new PlaybackError("Sin audio", "La pista terminó sin entregar audio", true);
            if (System.nanoTime() > deadline)
              throw new PlaybackError("Tiempo agotado", "YouTube no entregó audio en 30 s", false);
            Thread.sleep(25);
          }
          throw new InterruptedException();
        } catch (PlaybackError e) {
          if (!e.retryTrack || i + 1 == options.size()) throw e;
        } catch (RuntimeException | LinkageError e) {
          throw PlaybackError.youtube(e);
        } finally {
          if (!ready || closed) attempt.player.destroy();
        }
      }
      throw new PlaybackError("Sin coincidencias", "Sin pistas reproducibles en YouTube", true);
    }

    // En el hilo del servidor solo se consume una trama ya decodificada por tick.
    byte[] poll() throws PlaybackError {
      if (!ready) return null;
      Playback p = active;
      byte[] pcm = p.poll();
      if (pcm == null && p.failure != null) throw p.failure;
      return pcm;
    }

    boolean ended() {
      return ready && active.ended;
    }

    boolean seek(int seconds) {
      if (!ready) return false;
      AudioTrack track = active.player.getPlayingTrack();
      if (track == null || !track.isSeekable()) return false;
      active.first = null;
      track.setPosition(seconds * 1000L);
      return true;
    }

    @Override
    public void close() {
      closed = true;
      Playback p = active;
      if (p != null) p.player.destroy();
    }
  }
}
