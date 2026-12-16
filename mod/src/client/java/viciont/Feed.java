package viciont;

import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.player.event.AudioEventAdapter;
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackEndReason;
import com.sedmelluq.discord.lavaplayer.track.playback.AudioFrame;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.LongSupplier;

/**
 * Decodifica una pista de YouTube a PCM mono de 48 kHz y la entrega alineada con la línea de
 * tiempo del servidor. {@code clock} da la posición en milisegundos en la que debería sonar el
 * parlante ahora mismo, o {@link Long#MIN_VALUE} si ya no aplica.
 */
final class Feed implements AutoCloseable {
  record Chunk(long timecode, byte[] data) {}

  /** Convierte una opción (por ejemplo un resultado de búsqueda) en la pista que se reproduce. */
  interface Prepare {
    AudioTrack apply(AudioTrack option) throws Exception;
  }

  static final int BYTES_PER_MS = Resolver.RATE * 2 / 1000;
  private static final byte[] ZEROS = new byte[BYTES_PER_MS * 100];
  /** Lo que se decodifica antes de empezar: Minecraft pide cuatro segundos de golpe. */
  private static final long START_BUFFER = 4300;

  private final AudioPlayerManager manager;
  private final Prepare prepare;
  private final LongSupplier clock;
  final ArrayBlockingQueue<Chunk> queue = new ArrayBlockingQueue<>(450);
  private volatile AudioPlayer player;
  private volatile Thread feeder;
  private volatile Exception error;
  private volatile boolean ended, finished;
  volatile boolean closed;
  volatile String videoId = "";

  Feed(AudioPlayerManager manager, LongSupplier clock) {
    this(manager, t -> t, clock);
  }

  Feed(AudioPlayerManager manager, Prepare prepare, LongSupplier clock) {
    this.manager = manager;
    this.prepare = prepare;
    this.clock = clock;
  }

  // ---------------------------------------------------------------- carga

  /** Prueba las pistas en orden hasta que una entregue audio. Bloquea el hilo que la llama. */
  void open(List<AudioTrack> options, int seconds) throws Exception {
    Exception last = null;
    for (AudioTrack option : options) {
      if (closed) throw new CancellationException();
      try {
        AudioTrack ready = prepare.apply(option);
        if (closed) throw new CancellationException();
        start(ready, seconds * 1000L);
        String id = ready.getUserData() instanceof String s ? s : option.getIdentifier();
        videoId = Track.ID.matcher(id).matches() ? id : "";
        return;
      } catch (CancellationException e) {
        throw e;
      } catch (Exception e) {
        last = e;
        stopPlayer();
      }
    }
    throw last != null ? last : new IOException("Vídeo no disponible");
  }

  private void start(AudioTrack option, long duration) throws Exception {
    error = null;
    ended = false;
    finished = false;
    queue.clear();
    AudioTrack track = option.makeClone();
    long expected = clock.getAsLong();
    // Si el parlante ya va por la mitad, empezar un poco por delante para no perder la carga.
    if (expected > 2500 && expected + 1500 < duration && track.isSeekable())
      track.setPosition(expected + 800);
    AudioPlayer p = manager.createPlayer();
    p.addListener(
        new AudioEventAdapter() {
          @Override
          public void onTrackException(AudioPlayer player, AudioTrack t, FriendlyException e) {
            error = e;
          }

          @Override
          public void onTrackEnd(AudioPlayer player, AudioTrack t, AudioTrackEndReason reason) {
            if (reason == AudioTrackEndReason.LOAD_FAILED && error == null)
              error = new IOException("No se pudo cargar el audio");
            ended = true;
          }
        });
    player = p;
    p.playTrack(track);
    feeder = Thread.ofPlatform().daemon().name("ViciontParlante-audio").start(() -> feed(p));
    for (int round = 0; ; round++) {
      waitBuffered(Math.min(START_BUFFER, Math.max(400, duration - Math.max(0, expected))));
      Chunk first = queue.peek();
      long now = clock.getAsLong();
      // La carga tardó tanto que el audio ya quedó atrás: saltar otra vez por delante.
      if (round < 2
          && first != null
          && now != Long.MIN_VALUE
          && now - first.timecode() > 2500
          && now + 1500 < duration
          && track.isSeekable()) {
        track.setPosition(now + 1000);
        queue.clear();
        expected = now;
        continue;
      }
      return;
    }
  }

  private void waitBuffered(long ms) throws Exception {
    int frames = (int) Math.max(1, ms / 20);
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
    while (true) {
      if (closed) throw new CancellationException();
      if (error != null) throw error;
      if (queue.size() >= frames || (finished && !queue.isEmpty())) return;
      if (finished) throw new IOException("La pista terminó sin audio");
      if (System.nanoTime() > deadline) throw new TimeoutException("YouTube no entregó audio a tiempo");
      Thread.sleep(20);
    }
  }

  private void feed(AudioPlayer p) {
    try {
      while (!closed && player == p) {
        AudioFrame frame;
        try {
          frame = p.provide(200, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
          if (ended) break;
          continue;
        }
        if (frame == null) {
          if (ended || p.getPlayingTrack() == null) break;
          Thread.sleep(10);
          continue;
        }
        queue.put(new Chunk(frame.getTimecode(), frame.getData()));
      }
    } catch (InterruptedException ignored) {
    } catch (Exception e) {
      if (error == null) error = e;
    } finally {
      if (player == p) finished = true;
    }
  }

  private void stopPlayer() {
    AudioPlayer p = player;
    player = null;
    if (p != null) p.destroy();
    Thread f = feeder;
    if (f != null) f.interrupt();
    queue.clear();
  }

  @Override
  public void close() {
    closed = true;
    stopPlayer();
  }

  boolean finished() {
    return finished && queue.isEmpty();
  }

  // ---------------------------------------------------------------- lectura (hilo de sonido)

  private Chunk current;
  private int offset;
  private long pad, written, underrun, startNanos;
  private boolean aligned;

  long underrunMillis() {
    return underrun / BYTES_PER_MS;
  }

  /** Rellena todo el espacio libre de {@code out}. Pone silencio si aún no hay audio. */
  void read(ByteBuffer out) {
    if (!aligned) {
      aligned = true;
      startNanos = System.nanoTime();
      align();
    }
    while (out.hasRemaining()) {
      if (pad > 0) {
        int n = (int) Math.min(pad, Math.min(out.remaining(), ZEROS.length));
        out.put(ZEROS, 0, n);
        pad -= n;
        written += n;
        continue;
      }
      if (current == null || offset >= current.data().length) {
        current = queue.poll();
        offset = 0;
        if (current == null) {
          int n = Math.min(out.remaining(), ZEROS.length);
          out.put(ZEROS, 0, n);
          if (!finished) underrun += n;
          written += n;
          continue;
        }
        spectrum(current.data());
      }
      int n = Math.min(out.remaining(), current.data().length - offset);
      out.put(current.data(), offset, n);
      offset += n;
      written += n;
    }
  }

  /** Sitúa la lectura en la posición actual del parlante: silencio si va por delante, salto si va por detrás. */
  private void align() {
    long expected = clock.getAsLong();
    Chunk first = queue.peek();
    if (first == null || expected == Long.MIN_VALUE) return;
    long behind = expected - first.timecode();
    if (behind < 0) {
      pad = Math.min(-behind, 10_000) * BYTES_PER_MS;
      return;
    }
    while (true) {
      Chunk c = queue.peek();
      if (c == null || c.timecode() + c.data().length / BYTES_PER_MS > expected) break;
      queue.poll();
    }
    current = queue.poll();
    if (current != null) {
      offset = (int) Math.clamp((expected - current.timecode()) * BYTES_PER_MS, 0, current.data().length) & ~1;
      spectrum(current.data());
    }
  }

  // ---------------------------------------------------------------- ecualizador

  private static final int BANDS = 16, HISTORY = 512;
  private final long[] times = new long[HISTORY];
  private final float[][] levels = new float[HISTORY][];
  private float[] previous = new float[BANDS];
  private volatile int head = -1;

  /** Goertzel sobre cada trama de 20 ms, con la hora a la que sonará. */
  private void spectrum(byte[] pcm) {
    float[] next = new float[BANDS];
    int samples = pcm.length / 2;
    for (int i = 0; i < BANDS; i++) {
      double coefficient = 2 * Math.cos(2 * Math.PI * 60 * Math.pow(1.39, i) / Resolver.RATE);
      double a = 0, b = 0;
      for (int j = 0; j + 1 < pcm.length; j += 2) {
        int sample = (pcm[j] & 255) | (pcm[j + 1] << 8);
        double v = sample + coefficient * a - b;
        b = a;
        a = v;
      }
      double magnitude = Math.sqrt(Math.max(0, a * a + b * b - coefficient * a * b)) / (samples * 0.5);
      next[i] = (float) Math.clamp(Math.log1p(magnitude / 14) / 5, previous[i] * 0.9, 1);
    }
    previous = next;
    int index = (head + 1) % HISTORY;
    times[index] = startNanos + written * 1_000_000L / BYTES_PER_MS;
    levels[index] = next;
    head = index;
  }

  /** Nivel de una banda en lo que suena ahora mismo, de 0 a 1. */
  float band(int band) {
    int h = head;
    if (h < 0) return 0;
    long now = System.nanoTime();
    for (int k = 0; k < HISTORY; k++) {
      int index = Math.floorMod(h - k, HISTORY);
      float[] level = levels[index];
      if (level == null) return 0;
      if (times[index] <= now) return now - times[index] < 200_000_000L ? level[band] : 0;
    }
    return 0;
  }
}
