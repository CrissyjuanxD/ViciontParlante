package viciont;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.util.*;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.*;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.MinecraftClient;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

public final class ParlanteClient implements ClientModInitializer {
  static final int PROTOCOL = 3;
  static final Identifier SOUND = Identifier.of("viciontparlante", "parlante");

  private record Message(byte[] bytes) implements CustomPayload {
    static final Id<Message> ID = new Id<>(Identifier.of("viciontparlante", "player"));
    static final PacketCodec<RegistryByteBuf, Message> CODEC =
        PacketCodec.of(
            (msg, buf) -> buf.writeBytes(msg.bytes),
            buf -> {
              int length = buf.readableBytes();
              if (length > 1 << 20) throw new IllegalArgumentException("Mensaje demasiado largo");
              byte[] bytes = new byte[length];
              buf.readBytes(bytes);
              return new Message(bytes);
            });

    public Id<Message> getId() {
      return ID;
    }
  }

  private static final Map<UUID, SpeakerPlayer> players = new HashMap<>();
  private static boolean joined;

  static void send(String command) {
    if (ClientPlayNetworking.canSend(Message.ID))
      ClientPlayNetworking.send(new Message(command.getBytes(StandardCharsets.UTF_8)));
  }

  static SpeakerPlayer player(String id) {
    try {
      return players.get(UUID.fromString(id));
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  /** Envía la cola en partes de diez canciones para no pasar del límite de un paquete. */
  static void upload(String speaker, List<Track> tracks) {
    send("qbegin " + speaker);
    for (int i = 0; i < tracks.size(); i += 10) {
      JsonArray part = new JsonArray();
      for (Track t : tracks.subList(i, Math.min(i + 10, tracks.size()))) part.add(t.json());
      send("qadd " + part);
    }
    send("qend");
  }

  private static void stopAll() {
    players.values().forEach(SpeakerPlayer::close);
    players.clear();
  }

  @Override
  public void onInitializeClient() {
    YtDlp.home = FabricLoader.getInstance().getGameDir().resolve("viciontparlante");
    PayloadTypeRegistry.playS2C().register(Message.ID, Message.CODEC);
    PayloadTypeRegistry.playC2S().register(Message.ID, Message.CODEC);
    ClientTickEvents.END_CLIENT_TICK.register(
        client -> {
          if (client.player != null && !joined && ClientPlayNetworking.canSend(Message.ID)) {
            send("hello " + PROTOCOL);
            joined = true;
          }
          if (!players.isEmpty()) players.values().removeIf(p -> !p.tick(client));
        });
    ClientPlayConnectionEvents.DISCONNECT.register(
        (handler, client) ->
            client.execute(
                () -> {
                  joined = false;
                  stopAll();
                }));
    ClientLifecycleEvents.CLIENT_STOPPING.register(
        client -> {
          stopAll();
          Resolver.shutdown();
        });
    ClientPlayNetworking.registerGlobalReceiver(
        Message.ID,
        (msg, context) -> {
          try {
            receive(context.client(), msg.bytes());
          } catch (RuntimeException ignored) {
            // Un mensaje mal formado del servidor nunca debe cerrar el juego.
          }
        });
  }

  private static void receive(MinecraftClient client, byte[] bytes) {
    if (bytes.length < 1) return;
    String text = new String(bytes, 1, bytes.length - 1, StandardCharsets.UTF_8);
    switch (bytes[0]) {
      case 2, 3 -> {
        JsonObject state = JsonParser.parseString(text).getAsJsonObject();
        if (bytes[0] == 2 && !(client.currentScreen instanceof PlayerScreen))
          client.setScreen(new PlayerScreen());
        if (client.currentScreen instanceof PlayerScreen screen) screen.update(state);
      }
      case 4 -> {
        if (client.currentScreen instanceof PlayerScreen) client.setScreen(null);
      }
      case 5 -> sync(JsonParser.parseString(text).getAsJsonObject());
      case 6 -> {
        SpeakerPlayer p = player(text.strip());
        if (p != null) {
          p.close();
          players.remove(p.id);
        }
      }
      default -> {}
    }
  }

  private static void sync(JsonObject o) {
    UUID id = UUID.fromString(o.get("sp").getAsString());
    Track track = Track.read(o, "");
    if ((track.id().isEmpty() && track.title().isEmpty()) || track.seconds() <= 0) return;
    Track next = o.has("nd") ? Track.read(o, "n") : null;
    var state =
        new SpeakerPlayer.Sync(
            o.get("n").getAsInt(),
            track,
            next,
            o.get("t").getAsLong(),
            o.get("p").getAsBoolean(),
            System.nanoTime(),
            o.get("x").getAsDouble(),
            o.get("y").getAsDouble(),
            o.get("z").getAsDouble(),
            o.get("r").getAsInt(),
            o.get("v").getAsInt());
    players.computeIfAbsent(id, SpeakerPlayer::new).accept(state);
  }
}
