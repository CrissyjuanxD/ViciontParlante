package viciont;

import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import javax.sound.sampled.*;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.*;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.sound.SoundCategory;
import net.minecraft.util.Identifier;

public final class ParlanteClient implements ClientModInitializer {
  private record Message(byte[] bytes) implements CustomPayload {
    static final Id<Message> ID = new Id<>(Identifier.of("viciontparlante", "player"));
    static final PacketCodec<RegistryByteBuf, Message> CODEC =
        PacketCodec.of(
            (msg, buf) -> buf.writeBytes(msg.bytes),
            buf -> {
              int length = buf.readableBytes();
              if (length > 32766) throw new IllegalArgumentException("Mensaje demasiado largo");
              byte[] bytes = new byte[length];
              buf.readBytes(bytes);
              return new Message(bytes);
            });

    public Id<Message> getId() {
      return ID;
    }
  }

  // La canción de un efecto de ViciontEffects, no la de un parlante
  private static final int SHOW = 5;
  private boolean joined;
  private final ArrayBlockingQueue<byte[]> audio = new ArrayBlockingQueue<>(6);
  private volatile boolean unavailable;
  private volatile int session;

  static void send(String command) {
    if (ClientPlayNetworking.canSend(Message.ID))
      ClientPlayNetworking.send(new Message(command.getBytes(StandardCharsets.UTF_8)));
  }

  @Override
  public void onInitializeClient() {
    PayloadTypeRegistry.playS2C().register(Message.ID, Message.CODEC);
    PayloadTypeRegistry.playC2S().register(Message.ID, Message.CODEC);
    ClientTickEvents.END_CLIENT_TICK.register(
        client -> {
          if (client.player != null && !joined && ClientPlayNetworking.canSend(Message.ID)) {
            send("hello");
            joined = true;
          }
        });
    ClientPlayConnectionEvents.DISCONNECT.register(
        (handler, client) -> {
          joined = false;
          session++;
          audio.clear();
        });
    Thread.ofPlatform().daemon().name("ViciontParlante").start(this::listen);
    ClientPlayNetworking.registerGlobalReceiver(
        Message.ID,
        (msg, context) -> {
          var client = context.client();
          var bytes = msg.bytes();
          if (bytes.length < 1) return;
          if ((bytes[0] == 1 || bytes[0] == SHOW) && bytes.length == 2401) {
            if (!audio.offer(bytes)) {
              audio.poll();
              audio.offer(bytes);
            }
            return;
          }
          if (bytes[0] == 4) {
            if (client.currentScreen instanceof PlayerScreen) client.setScreen(null);
            return;
          }
          if (bytes[0] != 2 && bytes[0] != 3) return;
          try {
            var state =
                JsonParser.parseString(
                        new String(bytes, 1, bytes.length - 1, StandardCharsets.UTF_8))
                    .getAsJsonObject();
            if (bytes[0] == 2 && !(client.currentScreen instanceof PlayerScreen))
              client.setScreen(new PlayerScreen());
            if (client.currentScreen instanceof PlayerScreen screen)
              screen.update(state, unavailable);
          } catch (RuntimeException ignored) {
          }
        });
  }

  private static volatile float[] levels = new float[16];
  private static volatile long sampled;

  static float band(int index) {
    return System.nanoTime() - sampled < 200_000_000L ? levels[index] : 0;
  }

  // Goertzel on a 50 ms frame of the local 24 kHz mono mix.
  private static void spectrum(byte[] pcm) {
    float[] next = new float[levels.length];
    for (int i = 0; i < next.length; i++) {
      double coefficient = 2 * Math.cos(2 * Math.PI * 60 * Math.pow(1.39, i) / 24000);
      double a = 0, b = 0;
      for (int j = 0; j < pcm.length; j += 2) {
        int sample = (pcm[j] & 255) + (pcm[j + 1] << 8);
        double v = sample + coefficient * a - b;
        b = a;
        a = v;
      }
      double magnitude = Math.sqrt(Math.max(0, a * a + b * b - coefficient * a * b)) / 600;
      next[i] = (float) Math.clamp(Math.log1p(magnitude / 14) / 5, levels[i] * 0.79, 1);
    }
    levels = next;
    sampled = System.nanoTime();
  }

  // El volumen de cada uno, cuando ya se analizó: con la música bajita las luces se mueven igual.
  private static void soften(byte[] pcm, boolean show) {
    var options = MinecraftClient.getInstance().options;
    float gain =
        options.getSoundVolume(SoundCategory.MASTER)
            * options.getSoundVolume(show ? SoundCategory.RECORDS : SoundCategory.MUSIC);
    // La de un efecto, como las que son un archivo: con su propio volumen en ViciontEffects
    if (show && shared("vicionteffects:volumen") instanceof Supplier<?> s && s.get() instanceof Float f)
      gain *= f;
    for (int i = 0; i < pcm.length; i += 2) {
      int v = Math.round(((pcm[i] & 255) + (pcm[i + 1] << 8)) * gain);
      pcm[i] = (byte) v;
      pcm[i + 1] = (byte) (v >> 8);
    }
  }

  private static Object shared(String key) {
    return FabricLoader.getInstance().getObjectShare().get(key);
  }

  // Le pasa el trozo a ViciontEffects, si está, con el momento en que se va a oír.
  @SuppressWarnings("unchecked")
  private static void share(byte[] pcm, long heard) {
    if (shared("vicionteffects:en_vivo") instanceof BiConsumer<?, ?> lights)
      ((BiConsumer<byte[], Long>) lights).accept(pcm, heard);
  }

  private void listen() {
    var format = new AudioFormat(24000, 16, 1, true, false);
    while (true) {
      try {
        byte[] frame = audio.take();
        int current = session;
        try (var line = AudioSystem.getSourceDataLine(format)) {
          line.open(format, 9600);
          unavailable = false;
          line.start();
          // Un poco de margen: si un paquete se retrasa, no se corta
          line.write(new byte[4800], 0, 4800);
          while (current == session && frame != null) {
            byte[] pcm = Arrays.copyOfRange(frame, 1, frame.length);
            int waiting = line.getBufferSize() - line.available();
            share(pcm, System.nanoTime() + waiting * 1_000_000_000L / 48000);
            soften(pcm, frame[0] == SHOW);
            spectrum(pcm);
            line.write(pcm, 0, pcm.length);
            frame = audio.poll(750, java.util.concurrent.TimeUnit.MILLISECONDS);
          }
        }
      } catch (InterruptedException e) {
        return;
      } catch (Exception e) {
        unavailable = true;
        audio.clear();
        java.util.concurrent.locks.LockSupport.parkNanos(2_000_000_000L);
      }
    }
  }
}
