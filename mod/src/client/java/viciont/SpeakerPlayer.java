package viciont;

import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import javax.sound.sampled.AudioFormat;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.sound.AudioStream;
import net.minecraft.client.sound.MovingSoundInstance;
import net.minecraft.client.sound.SoundInstance;
import net.minecraft.client.sound.SoundLoader;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvent;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.BufferUtils;

/** Un parlante que este cliente oye: sigue la línea de tiempo del servidor y lo reproduce en 3D. */
final class SpeakerPlayer {
  /** Último estado recibido del servidor. {@code position} se midió en {@code received}. */
  record Sync(
      int serial,
      Track track,
      Track next,
      long position,
      boolean paused,
      long received,
      double x,
      double y,
      double z,
      int radius,
      int volume) {
    long expected() {
      return paused ? position : position + (System.nanoTime() - received) / 1_000_000L;
    }
  }

  final UUID id;
  volatile Sync sync;
  private long seen;
  private Session session;
  private int failedSerial = Integer.MIN_VALUE, restarts;
  private String failure = "";

  SpeakerPlayer(UUID id) {
    this.id = id;
  }

  long expectedFor(int serial) {
    Sync s = sync;
    return s == null || s.serial() != serial ? Long.MIN_VALUE : s.expected();
  }

  void accept(Sync next) {
    Sync old = sync;
    sync = next;
    seen = System.nanoTime();
    if (old == null || old.serial() != next.serial() || !old.track().equals(next.track())) {
      restarts = 0;
      failedSerial = Integer.MIN_VALUE;
      restart();
    } else if (session == null && failedSerial != next.serial()) restart();
    if (next.next() != null && (old == null || !next.next().equals(old.next())))
      Resolver.get().prefetch(next.next());
  }

  private void restart() {
    if (session != null) session.close();
    session = null;
    Sync s = sync;
    if (s == null || s.paused() || s.expected() >= s.track().seconds() * 1000L - 1000) return;
    session = new Session(s.serial(), s.track());
    session.start();
  }

  /** Devuelve false cuando el servidor dejó de enviar este parlante. */
  boolean tick(MinecraftClient client) {
    if (System.nanoTime() - seen > 6_000_000_000L) {
      close();
      return false;
    }
    Session s = session;
    if (s == null) return true;
    if (s.failed) {
      failure = s.status;
      failedSerial = s.serial;
      s.close();
      session = null;
    } else if (s.ready && s.sound == null) {
      s.play(client);
    } else if (s.sound != null) {
      long age = System.nanoTime() - s.started;
      boolean lost = age > 2_000_000_000L && !client.getSoundManager().isPlaying(s.sound);
      boolean starving = s.feed.underrunMillis() > 1500;
      if (lost || starving) {
        if (++restarts <= 3) restart();
        else {
          failure = lost ? "Sin salida de audio" : "Conexión lenta";
          failedSerial = s.serial;
          s.close();
          session = null;
        }
      }
    }
    return true;
  }

  void close() {
    if (session != null) session.close();
    session = null;
  }

  /** Volumen según la distancia: completo junto al parlante y nulo al llegar al radio. */
  float gain() {
    MinecraftClient client = MinecraftClient.getInstance();
    Sync s = sync;
    if (client.player == null || s == null) return 0;
    double d = client.player.getEyePos().distanceTo(new Vec3d(s.x(), s.y(), s.z()));
    double r = Math.max(3, s.radius());
    double g = d <= 1.5 ? 1 : Math.clamp(1 - (d - 1.5) / (r - 1.5), 0, 1);
    return (float) (g * Math.clamp(s.volume(), 0, 100) / 100.0);
  }

  /** Estado de la reproducción en este PC, o null si no hay nada que decir. */
  String status() {
    Session s = session;
    Sync current = sync;
    if (s != null) return s.status;
    if (current != null && failedSerial == current.serial()) return failure;
    return null;
  }

  float band(int i) {
    Session s = session;
    return s != null && s.sound != null ? s.feed.band(i) : 0;
  }

  String videoId() {
    Session s = session;
    return s != null ? s.feed.videoId : "";
  }

  /** Un intento de reproducir una canción en un punto concreto. */
  private final class Session {
    final int serial;
    final Track track;
    final Feed feed;
    volatile boolean ready, failed;
    volatile String status = "Cargando audio…";
    Sound sound;
    long started;

    Session(int serial, Track track) {
      this.serial = serial;
      this.track = track;
      Resolver resolver = Resolver.get();
      feed = new Feed(resolver.manager, resolver::prepare, () -> expectedFor(serial));
    }

    void start() {
      Resolver resolver = Resolver.get();
      resolver.workers.execute(
          () -> {
            try {
              open(resolver);
              ready = true;
            } catch (CancellationException ignored) {
            } catch (Exception e) {
              if (!feed.closed) {
                status = Resolver.describe(e);
                failed = true;
              }
            }
          });
    }

    private void open(Resolver resolver) throws Exception {
      Exception first;
      try {
        feed.open(resolver.candidates(track), track.seconds());
        return;
      } catch (CancellationException e) {
        throw e;
      } catch (Exception e) {
        first = e;
      }
      if (track.id().isEmpty() || feed.closed) throw first;
      // El vídeo exacto no se puede reproducir en este PC: otra versión de la misma canción.
      status = "Buscando otra versión…";
      List<AudioTrack> others;
      try {
        others =
            resolver.search(track).stream()
                .filter(t -> !t.getIdentifier().equals(track.id()))
                .toList();
      } catch (Exception e) {
        throw first;
      }
      if (others.isEmpty()) throw first;
      try {
        feed.open(others, track.seconds());
      } catch (CancellationException e) {
        throw e;
      } catch (Exception e) {
        throw first;
      }
    }

    void play(MinecraftClient client) {
      sound = new Sound(SpeakerPlayer.this, new Stream(feed));
      started = System.nanoTime();
      status = "Reproduciendo";
      client.getSoundManager().play(sound);
    }

    void close() {
      feed.close();
      if (sound != null) {
        sound.finish();
        MinecraftClient.getInstance().getSoundManager().stop(sound);
      }
    }
  }

  /** Lo que Minecraft lee en bloques de un segundo desde su hilo de sonido. */
  private static final class Stream implements AudioStream {
    private static final AudioFormat FORMAT = new AudioFormat(Resolver.RATE, 16, 1, true, false);
    private final Feed feed;

    Stream(Feed feed) {
      this.feed = feed;
    }

    @Override
    public AudioFormat getFormat() {
      return FORMAT;
    }

    /**
     * Un único búfer reutilizado: Minecraft copia los datos a OpenAL (alBufferData) en cuanto se
     * los devolvemos, así que no hace falta reservar memoria nueva cada segundo.
     */
    private ByteBuffer buffer;

    @Override
    public ByteBuffer read(int size) {
      int bytes = Math.max(2, size & ~1);
      if (buffer == null || buffer.capacity() < bytes) buffer = BufferUtils.createByteBuffer(bytes);
      ByteBuffer out = buffer;
      out.clear().limit(bytes);
      feed.read(out);
      out.flip();
      return out;
    }

    @Override
    public void close() {}
  }

  /** Sonido situado en el parlante. El volumen se recalcula en cada tick según la distancia. */
  private static final class Sound extends MovingSoundInstance {
    private final SpeakerPlayer owner;
    private final Stream stream;

    Sound(SpeakerPlayer owner, Stream stream) {
      super(SoundEvent.of(ParlanteClient.SOUND), SoundCategory.RECORDS, SoundInstance.createRandom());
      this.owner = owner;
      this.stream = stream;
      attenuationType = AttenuationType.NONE;
      relative = false;
      repeat = false;
      tick();
    }

    @Override
    public void tick() {
      Sync s = owner.sync;
      if (s != null) {
        x = s.x();
        y = s.y();
        z = s.z();
      }
      volume = owner.gain();
    }

    @Override
    public boolean shouldAlwaysPlay() {
      return true;
    }

    @Override
    public CompletableFuture<AudioStream> getAudioStream(
        SoundLoader loader, Identifier id, boolean repeatInstantly) {
      return CompletableFuture.completedFuture(stream);
    }

    void finish() {
      setDone();
    }
  }
}
