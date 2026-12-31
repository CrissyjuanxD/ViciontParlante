package viciont;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.sound.SoundCategory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.watermedia.api.player.ALEngine;
import org.watermedia.api.util.SampleType;

/**
 * Lo que este mod y ViciontEffects se dejan en el ObjectShare de Fabric. Ninguno necesita al otro
 * para arrancar: si falta, estas cosas no las usa nadie.
 */
public final class Effects {
  private static final Logger LOG = LoggerFactory.getLogger("ViciontParlante");
  /** Como lo pide ViciontEffects: un canal de 16 bits a 24 kHz, en trozos de 400 muestras. */
  private static final int HZ = 24000, BLOCK = 400;

  /** El reproductor que siguen las luces. Solo hay uno: dos músicas mezcladas no tienen ritmo. */
  private static volatile ALEngine leader;
  private static boolean broken;
  // Lo que queda a medias entre un trozo y el siguiente. Solo dentro de heard()
  private static ALEngine last;
  private static float[] mono = new float[8192];
  private static float sum, value;
  private static int held, count, phase;

  private Effects() {}

  private static Object shared(String key) {
    return FabricLoader.getInstance().getObjectShare().get(key);
  }

  static void share() {
    var share = FabricLoader.getInstance().getObjectShare();
    Function<String, CompletableFuture<Object[]>> look = Effects::look;
    share.put("viciontparlante:mira", look);
    Function<String, Double> second = ParlanteClient::second;
    share.put("viciontparlante:segundo", second);
  }

  /** Para el editor de efectos: título, segundos y, si no se puede poner, el motivo. */
  private static CompletableFuture<Object[]> look(String link) {
    return CompletableFuture.supplyAsync(
        () -> {
          try {
            String song = Resolver.single(link);
            if (song == null) throw new IllegalArgumentException("Tiene que ser el enlace de una sola canción");
            // Se deja ya preparando el audio: lo siguiente es oírla en la vista previa
            Track t = Resolver.get().load(song, true, false).tracks().getFirst();
            String title = t.title(), artist = t.artist();
            // En YouTube el título casi siempre trae ya el artista, y en un archivo suelto es la página
            boolean alone = !t.url().isEmpty() || artist.isEmpty()
                || title.toLowerCase(Locale.ROOT).contains(artist.toLowerCase(Locale.ROOT));
            return new Object[] {alone ? title : title + " - " + artist, (double) t.seconds(), null};
          } catch (Exception | LinkageError e) {
            return new Object[] {"", 0.0, Resolver.describe(e)};
          }
        },
        Resolver.get().workers);
  }

  /** La canción de un efecto suena como las que son un archivo: con Bloques musicales y el volumen de ViciontEffects. */
  static float volume() {
    float volume = MinecraftClient.getInstance().options.getSoundVolume(SoundCategory.RECORDS);
    if (shared("vicionteffects:volumen") instanceof Supplier<?> s && s.get() instanceof Float f) volume *= f;
    return volume;
  }

  static void follow(ALEngine engine) {
    if (leader != engine) leader = engine;
  }

  public static boolean follows(ALEngine engine) {
    return engine == leader && !broken;
  }

  /**
   * Un trozo que se acaba de mandar a OpenAL y termina de oírse dentro de {@code pendingMs}. Lo
   * llama el hilo del reproductor: aquí nada puede fallar hacia fuera, o se cortaría la canción.
   */
  public static synchronized void heard(ALEngine engine, ByteBuffer data, long pendingMs) {
    try {
      if (!(shared("vicionteffects:en_vivo") instanceof BiConsumer<?, ?> lights)) return;
      if (engine != last) {
        last = engine;
        held = count = phase = 0;
        sum = value = 0;
      }
      int channels = engine.channels(), rate = engine.sampleRate();
      SampleType type = engine.sampleType();
      if (type == null || channels < 1 || rate < 1) return;
      ByteBuffer in = data.duplicate().order(ByteOrder.nativeOrder());
      int frames = in.remaining() / (channels * type.bytes());
      int most = held + (int) ((long) frames * HZ / rate) + 2;
      if (mono.length < most) mono = Arrays.copyOf(mono, most * 2);
      for (int i = 0; i < frames; i++) {
        float all = 0;
        for (int c = 0; c < channels; c++) all += sample(in, type);
        sum += all / channels;
        count++;
        phase += HZ;
        while (phase >= rate) {
          phase -= rate;
          if (count > 0) value = sum / count;
          mono[held++] = value;
          sum = 0;
          count = 0;
        }
      }
      int whole = held - held % BLOCK;
      if (whole == 0) return;
      long first = System.nanoTime() + pendingMs * 1_000_000L - held * 1_000_000_000L / HZ;
      byte[] pcm = new byte[whole * 2];
      for (int i = 0; i < whole; i++) {
        int v = Math.clamp(Math.round(mono[i] * 32767), -32768, 32767);
        pcm[i * 2] = (byte) v;
        pcm[i * 2 + 1] = (byte) (v >> 8);
      }
      held -= whole;
      System.arraycopy(mono, whole, mono, 0, held);
      give(lights, pcm, first);
    } catch (RuntimeException | LinkageError e) {
      broken = true;
      LOG.warn("Las luces de ViciontEffects dejan de seguir la música", e);
    }
  }

  @SuppressWarnings("unchecked")
  private static void give(BiConsumer<?, ?> lights, byte[] pcm, long first) {
    ((BiConsumer<byte[], Long>) lights).accept(pcm, first);
  }

  private static float sample(ByteBuffer in, SampleType type) {
    return switch (type) {
      case U8 -> ((in.get() & 255) - 128) / 128f;
      case S16 -> in.getShort() / 32768f;
      case S32 -> in.getInt() / 2147483648f;
      case FLT -> in.getFloat();
      case DBL -> (float) in.getDouble();
    };
  }
}
