package viciont;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.util.*;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.*;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.MinecraftClient;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ParlanteClient implements ClientModInitializer {
  static final int PROTOCOL = 6;
  private static final Logger LOG = LoggerFactory.getLogger("ViciontParlante");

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
  // Saludo con el servidor: se repite hasta que confirma, y otra vez en cada conexión o cambio de
  // servidor (con proxies como Velocity no hay desconexión entre servidores).
  private static Object connection;
  private static boolean welcomed;
  private static int hellos;
  private static long nextHello;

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

  /**
   * Envía canciones en partes de 25 para no pasar del límite de un paquete. Con {@code append} se
   * añaden al final de la cola; si no, la sustituyen y empieza por la canción {@code start}.
   */
  static void upload(String speaker, List<Track> tracks, boolean append, int start) {
    send("qbegin " + speaker + (append ? " add" : ""));
    for (int i = 0; i < tracks.size(); i += 25) {
      JsonArray part = new JsonArray();
      for (Track t : tracks.subList(i, Math.min(i + 25, tracks.size()))) part.add(t.json());
      send("qadd " + part);
    }
    send(append || start <= 0 ? "qend" : "qend " + start);
  }

  static void upload(String speaker, List<Track> tracks) {
    upload(speaker, tracks, false, 0);
  }

  /** Por qué segundo va la canción de ese enlace, si es la de un efecto y se está oyendo; si no, null. */
  static Double second(String link) {
    for (SpeakerPlayer p : players.values()) {
      double second = p.second(link);
      if (second >= 0) return second;
    }
    return null;
  }

  private static void stopAll() {
    players.values().forEach(SpeakerPlayer::close);
    players.clear();
  }

  /**
   * Minecraft está a punto de apagar su motor de sonido (lo llama el mixin). Solo desde el hilo del
   * juego, que es el único que toca los parlantes; si no, se encarga la comprobación de cada tick.
   */
  public static void soundStopping() {
    MinecraftClient client = MinecraftClient.getInstance();
    if (client == null || !client.isOnThread()) return;
    for (SpeakerPlayer p : players.values()) {
      try {
        p.soundStopping();
      } catch (RuntimeException e) {
        LOG.warn("No se pudo soltar el audio de un parlante", e);
      }
    }
  }

  /** Un fallo en un parlante nunca cierra el juego: se suelta su audio y se vuelve a crear solo. */
  private static boolean tick(SpeakerPlayer p, MinecraftClient client) {
    try {
      return p.tick(client);
    } catch (RuntimeException e) {
      LOG.warn("Fallo en un parlante, se vuelve a cargar su audio", e);
      try {
        p.close();
      } catch (RuntimeException ignored) {
      }
      return false; // el siguiente aviso del servidor lo crea de nuevo
    }
  }

  @Override
  public void onInitializeClient() {
    Effects.share();
    PayloadTypeRegistry.playS2C().register(Message.ID, Message.CODEC);
    PayloadTypeRegistry.playC2S().register(Message.ID, Message.CODEC);
    ClientTickEvents.END_CLIENT_TICK.register(
        client -> {
          Object handler = client.getNetworkHandler();
          if (handler != connection) {
            connection = handler;
            welcomed = false;
            hellos = 0;
            nextHello = 0;
            stopAll();
          }
          long now = System.currentTimeMillis();
          if (handler != null && client.player != null && !welcomed && hellos < 8 && now >= nextHello
              && ClientPlayNetworking.canSend(Message.ID)) {
            send("hello " + PROTOCOL);
            hellos++;
            nextHello = now + 2500;
          }
          if (!players.isEmpty()) players.values().removeIf(p -> !tick(p, client));
          SpeakerPlayer first = null;
          for (SpeakerPlayer p : players.values())
            if (p.lead() > (first == null ? 0 : first.lead())) first = p;
          Effects.follow(first == null ? null : first.engine());
        });
    ClientPlayConnectionEvents.DISCONNECT.register(
        (handler, client) ->
            client.execute(
                () -> {
                  connection = null;
                  welcomed = false;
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
      case 7 -> { // el servidor no sabe que tenemos el mod: saludar ya
        welcomed = false;
        hellos = 0;
        nextHello = 0;
      }
      case 8 -> {
        welcomed = true;
        send("effects"); // este mod también sabe poner las canciones de los efectos
        try {
          Media.warmUp(); // prepara yt-dlp en segundo plano para que la primera canción no espere
        } catch (LinkageError ignored) {
        }
      }
      case 6 -> {
        SpeakerPlayer p = player(text.strip());
        if (p != null) {
          p.close();
          players.remove(p.id);
        }
      }
      case 9 -> { // la canción de un efecto que se acabó: se apaga poco a poco
        SpeakerPlayer p = player(text.strip());
        if (p != null) p.fadeOut();
      }
      default -> {}
    }
  }

  private static void sync(JsonObject o) {
    UUID id = UUID.fromString(o.get("sp").getAsString());
    Track track = Track.read(o, "");
    // La canción de un efecto trae su enlace: puede llegar sin título
    String link = o.has("e") ? o.get("e").getAsString() : "";
    if ((track.id().isEmpty() && track.title().isEmpty() && link.isEmpty()) || track.seconds() <= 0) return;
    Track next = o.has("nd") ? Track.read(o, "n") : null;
    var state =
        new SpeakerPlayer.Sync(
            o.get("n").getAsInt(),
            o.has("q") ? o.get("q").getAsInt() : 0,
            o.has("w") && o.get("w").getAsBoolean(),
            track,
            next,
            o.get("t").getAsLong(),
            o.get("p").getAsBoolean(),
            System.nanoTime(),
            o.get("x").getAsDouble(),
            o.get("y").getAsDouble(),
            o.get("z").getAsDouble(),
            o.get("r").getAsInt(),
            o.get("v").getAsInt(),
            o.has("len") ? o.get("len").getAsLong() : 0,
            link);
    players.computeIfAbsent(id, SpeakerPlayer::new).accept(state);
  }
}
