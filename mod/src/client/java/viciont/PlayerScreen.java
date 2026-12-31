package viciont;

import com.google.gson.*;
import java.text.Normalizer;
import java.util.*;
import java.util.function.IntConsumer;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.gui.Click;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.input.KeyInput;
import net.minecraft.client.texture.*;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

final class PlayerScreen extends Screen {
  private static final Identifier COVER = Identifier.of("viciontparlante", "portada");
  private static final int LILAC = 0xffc39aff,
      PINK = 0xffffabcd,
      WHITE = 0xfff4efff,
      GRAY = 0xffcac1d6;

  private record Hit(int x, int y, int w, int h, IntConsumer action) {
    boolean contains(int a, int b) {
      return a >= x && a < x + w && b >= y && b < y + h;
    }
  }

  /** Tamaño de la carcasa y filas visibles de la cola. */
  private static final int W = 456, H = 232, ROWS = 9, ROW = 12, LIST_Y = 83;

  private record Song(String title, String artist, int seconds, String key) {}

  private final List<Hit> hits = new ArrayList<>();
  private final List<Song> songs = new ArrayList<>();
  private final List<Integer> shown = new ArrayList<>();
  private TextFieldWidget field, filter;
  private JsonObject state = new JsonObject();
  private boolean art, searching, adding, dragging;
  private String cover = "", notice;
  private long noticeUntil;
  private int x, y, mx, my, scroll, lastIndex = -1;
  private float scale = 1;

  PlayerScreen() {
    super(Text.literal("ViciontParlante"));
  }

  private String str(String k) {
    return state.has(k) ? state.get(k).getAsString() : "";
  }

  private int num(String k) {
    return state.has(k) ? state.get(k).getAsInt() : 0;
  }

  private boolean on(String k) {
    return state.has(k) && state.get(k).getAsBoolean();
  }

  @Override
  protected void init() {
    // En ventanas pequeñas se dibuja todo más pequeño en vez de cortarlo.
    scale = Math.min(1f, Math.min((width - 8) / (float) W, (height - 8) / (float) H));
    x = Math.round((width / scale - W) / 2);
    y = Math.round((height / scale - H) / 2);
    String url = field == null ? "" : field.getText();
    String query = filter == null ? "" : filter.getText();
    field =
        addDrawableChild(
            new TextFieldWidget(textRenderer, x + 17, y + 30, 310, 12, Text.literal("Enlace")));
    field.setDrawsBackground(false);
    field.setMaxLength(800);
    field.setPlaceholder(Text.literal("Pega un enlace de YouTube, Spotify o MP3"));
    field.setText(url);
    field.setEditable(on("edit"));
    filter =
        addDrawableChild(
            new TextFieldWidget(textRenderer, x + 233, y + 69, 190, 10, Text.literal("Buscar")));
    filter.setDrawsBackground(false);
    filter.setMaxLength(60);
    filter.setPlaceholder(Text.literal("Buscar en la cola…"));
    filter.setText(query);
    filter.setChangedListener(text -> refilter());
    setInitialFocus(field);
  }

  void update(JsonObject state) {
    this.state = state;
    field.setEditable(on("edit"));
    if (state.get("queue") instanceof JsonArray queue) {
      songs.clear();
      for (JsonElement e : queue) {
        JsonArray row = e.getAsJsonArray();
        String title = row.get(0).getAsString(), artist = row.get(1).getAsString();
        songs.add(new Song(title, artist, row.get(2).getAsInt(), fold(title + " " + artist)));
      }
      lastIndex = -1;
      refilter();
    }
    if (num("index") != lastIndex) {
      lastIndex = num("index");
      if (filter.getText().isBlank()) reveal(lastIndex);
    }
    refreshCover();
  }

  /** Minúsculas y sin tildes, para que «cancion» encuentre «Canción». */
  private static String fold(String text) {
    return Normalizer.normalize(text, Normalizer.Form.NFD)
        .replaceAll("\\p{M}", "")
        .toLowerCase(Locale.ROOT);
  }

  private void refilter() {
    String[] words = fold(filter.getText()).strip().split("\\s+");
    shown.clear();
    for (int i = 0; i < songs.size(); i++) {
      String key = songs.get(i).key();
      boolean match = true;
      for (String w : words) if (!key.contains(w)) match = false;
      if (match) shown.add(i);
    }
    scroll = 0;
    if (filter.getText().isBlank()) reveal(num("index"));
  }

  private int maxScroll() {
    return Math.max(0, shown.size() - ROWS);
  }

  /** Desplaza la lista para que se vea la canción {@code index} si está entre las mostradas. */
  private void reveal(int index) {
    int row = shown.indexOf(index);
    if (row >= 0 && (row < scroll || row >= scroll + ROWS))
      scroll = Math.clamp(row - ROWS / 2, 0, maxScroll());
  }

  private SpeakerPlayer speaker() {
    return ParlanteClient.player(str("sp"));
  }

  /** La portada se descarga en este PC: Spotify si la hay, si no la miniatura del vídeo. */
  private void refreshCover() {
    String video = str("vid");
    SpeakerPlayer speaker = speaker();
    if (video.isEmpty() && speaker != null) video = speaker.videoId();
    String url = num("size") == 0 ? "" : Covers.url(str("img"), video);
    if (url.equals(cover)) return;
    cover = url;
    clearArt();
    if (url.isEmpty()) return;
    Covers.load(url)
        .thenAccept(
            pixels ->
                client.execute(
                    () -> {
                      if (!url.equals(cover) || client.currentScreen != this) return;
                      NativeImage image = new NativeImage(Covers.SIZE, Covers.SIZE, false);
                      for (int py = 0; py < Covers.SIZE; py++)
                        for (int px = 0; px < Covers.SIZE; px++)
                          image.setColorArgb(px, py, pixels[py * Covers.SIZE + px]);
                      clearArt();
                      client
                          .getTextureManager()
                          .registerTexture(COVER, new NativeImageBackedTexture(() -> "Portada", image));
                      art = true;
                    }));
  }

  @Override
  public void tick() {
    if (str("vid").isEmpty()) refreshCover();
    if (noticeUntil != 0 && System.currentTimeMillis() > noticeUntil) {
      noticeUntil = 0;
      notice = null;
    }
  }

  private void clearArt() {
    if (art) client.getTextureManager().destroyTexture(COVER);
    art = false;
  }

  @Override
  public void removed() {
    clearArt();
    ParlanteClient.send("close");
    super.removed();
  }

  @Override
  public boolean shouldPause() {
    return false;
  }

  /**
   * El enlace se resuelve en este PC y el servidor solo recibe las canciones. «Cargar» sustituye la
   * cola; «Añadir» las pone al final, para ir haciendo tu propia lista.
   */
  private void load(boolean append) {
    String link = field.getText().strip();
    String target = str("sp");
    if (!on("edit") || link.isEmpty() || searching || target.isEmpty()) return;
    int room = Resolver.MAX - songs.size();
    if (append && room <= 0) {
      say("La cola está llena (" + Resolver.MAX + ")");
      return;
    }
    setFocused(null);
    searching = true;
    adding = append;
    noticeUntil = 0;
    notice = append ? "Añadiendo…" : "Buscando música…";
    if (!append || songs.isEmpty()) ParlanteClient.send("searching");
    // Solo se prepara el audio si lo que se carga va a sonar ya.
    Resolver.get()
        .resolveLink(link, !append || songs.isEmpty(), on("shuffle"))
        .whenComplete(
            (loaded, error) ->
                client.execute(
                    () -> {
                      searching = false;
                      if (error != null || loaded.tracks().isEmpty()) {
                        say(error != null ? Resolver.describe(error) : "Sin canciones públicas");
                        ParlanteClient.send("searchfail");
                        return;
                      }
                      List<Track> tracks = loaded.tracks();
                      if (!append) {
                        notice = null;
                        ParlanteClient.upload(target, tracks, false, loaded.start());
                        return;
                      }
                      int space = Math.max(1, Resolver.MAX - songs.size());
                      if (tracks.size() > space) tracks = tracks.subList(0, space);
                      ParlanteClient.upload(target, tracks, true, 0);
                      if (field.getText().strip().equals(link)) field.setText("");
                      say(tracks.size() == 1
                          ? "Añadida: " + tracks.getFirst().title()
                          : tracks.size() + " canciones añadidas");
                    }));
  }

  /** Aviso que se borra solo a los pocos segundos. */
  private void say(String text) {
    notice = text;
    noticeUntil = System.currentTimeMillis() + 4000;
  }

  @Override
  public boolean keyPressed(KeyInput key) {
    if (field.isFocused() && (key.key() == 257 || key.key() == 335)) {
      load(false);
      return true;
    }
    return super.keyPressed(key);
  }

  private Click virtual(Click click) {
    return new Click(click.x() / scale, click.y() / scale, click.buttonInfo());
  }

  @Override
  public boolean mouseClicked(Click click, boolean twice) {
    click = virtual(click);
    if (click.button() == 0) {
      int a = (int) click.x() - x, b = (int) click.y() - y;
      if (a >= 433 && a < 442 && b >= LIST_Y && b < LIST_Y + ROWS * ROW && maxScroll() > 0) {
        setFocused(null);
        dragging = true;
        drag(b);
        return true;
      }
      for (Hit h : hits)
        if (h.contains(a, b)) {
          setFocused(null);
          h.action.accept(a - h.x);
          return true;
        }
    }
    return super.mouseClicked(click, twice);
  }

  private void drag(int b) {
    int thumb = thumb();
    float f = (b - LIST_Y - thumb / 2f) / Math.max(1, ROWS * ROW - thumb);
    scroll = Math.clamp(Math.round(f * maxScroll()), 0, maxScroll());
  }

  private int thumb() {
    return Math.max(10, ROWS * ROW * ROWS / Math.max(ROWS, shown.size()));
  }

  @Override
  public boolean mouseDragged(Click click, double dx, double dy) {
    click = virtual(click);
    if (dragging) {
      drag((int) click.y() - y);
      return true;
    }
    return super.mouseDragged(click, dx / scale, dy / scale);
  }

  @Override
  public boolean mouseReleased(Click click) {
    dragging = false;
    return super.mouseReleased(virtual(click));
  }

  @Override
  public boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
    int a = (int) (mouseX / scale) - x, b = (int) (mouseY / scale) - y;
    if (a >= 210 && a < 446 && b >= 48 && b < 222) {
      scroll = Math.clamp(scroll - (int) Math.signum(vertical) * 3, 0, maxScroll());
      return true;
    }
    return super.mouseScrolled(mouseX / scale, mouseY / scale, horizontal, vertical);
  }

  @Override
  public void mouseMoved(double mouseX, double mouseY) {
    super.mouseMoved(mouseX / scale, mouseY / scale);
  }

  private void rect(DrawContext c, int a, int b, int w, int h, int color) {
    c.fill(x + a, y + b, x + a + w, y + b + h, color);
  }

  private void label(DrawContext c, String s, int a, int b, int color, int width) {
    if (textRenderer.getWidth(s) > width) s = textRenderer.trimToWidth(s, width - 9) + "…";
    c.drawTextWithShadow(textRenderer, s, x + a, y + b, color);
  }

  private void sprite(DrawContext c, String name, int a, int b, int w, int h) {
    c.drawTexture(
        RenderPipelines.GUI_TEXTURED,
        Identifier.of("viciontparlante", "textures/gui/" + name + ".png"),
        x + a,
        y + b,
        0f,
        0f,
        w,
        h,
        w,
        h);
  }

  private boolean area(int a, int b, int w, int h, boolean enabled, IntConsumer action) {
    if (!enabled) return false;
    Hit hit = new Hit(a, b, w, h, action);
    hits.add(hit);
    return hit.contains(mx, my);
  }

  private void arrow(DrawContext c, int a, int b, int direction, int color) {
    for (int i = 0; i < 5; i++) rect(c, a + direction * i, b - 4 + i, 1, 9 - i * 2, color);
  }

  private void key(DrawContext c, int center, String command) {
    boolean play = command.equals("pause");
    int size = play ? 31 : 25;
    int a = center - size / 2, b = 151 - size / 2;
    boolean hot = area(a, b, size, size, on("edit"), i -> ParlanteClient.send(command));
    sprite(c, hot ? "luz" : play ? "rosa" : "tecla", a, b, size, size);
    int color = hot ? LILAC : play ? PINK : WHITE;
    switch (command) {
      case "prev", "next" -> {
        int sign = command.equals("prev") ? -1 : 1;
        arrow(c, center - 3 * sign, 151, sign, color);
        rect(c, center + 5 * sign - 1, 147, 2, 9, color);
      }
      case "stop" -> rect(c, center - 3, 148, 7, 7, 0xffff8686);
      case "pause" -> {
        if (on("playing")) {
          rect(c, center - 4, 146, 3, 11, color);
          rect(c, center + 2, 146, 3, 11, color);
        } else {
          for (int i = 0; i < 9; i++)
            rect(c, center - 3 + i, 146 + i * 5 / 8, 1, 11 - 2 * (i * 5 / 8), color);
        }
      }
      default -> {
        String text = center < 95 ? "-10" : "+10";
        label(c, text, center - textRenderer.getWidth(text) / 2, 147, color, 20);
      }
    }
  }

  private void meter(
      DrawContext c, String title, int b, String key, int min, int max, int color, String unit) {
    int value = num(key);
    label(c, title, 18, b, WHITE, 46);
    boolean hot =
        area(
            65,
            b - 3,
            95,
            14,
            on("edit") && max > min,
            i -> ParlanteClient.send(key + " " + (min + Math.round(i * (max - min) / 94f))));
    for (int i = 0; i < 19; i++) {
      int shade = i < Math.round(value * 19f / Math.max(1, max)) ? color : 0xff343b43;
      rect(c, 65 + i * 5, b, 4, 8, shade);
      rect(c, 65 + i * 5, b, 4, 1, shade == color ? WHITE : 0xff4b515b);
    }
    label(c, value + unit, 166, b, hot ? WHITE : color, 34);
  }

  /** Estados normales en morado pastel; los fallos en rojo pastel. */
  private static final int GOOD = 0xffd9c4ff, BAD = 0xffffa8a8;
  private static final Set<String> FINE =
      Set.of("Reproduciendo", "En pausa", "Listo", "En espera", "Fin de la lista", "Tu música", "Oyente");

  private static boolean good(String status) {
    return status == null || status.isEmpty() || status.endsWith("…") || FINE.contains(status)
        || status.startsWith("Añadida: ") || status.endsWith(" canciones añadidas");
  }

  private String time(int seconds) {
    return "%d:%02d".formatted(seconds / 60, seconds % 60);
  }

  private void display(DrawContext c) {
    if (art)
      c.drawTexture(RenderPipelines.GUI_TEXTURED, COVER, x + 16, y + 54, 0f, 0f, 60, 60, 60, 60);
    label(c, num("size") == 0 ? "Tu música" : str("title"), 82, 55, WHITE, 117);
    label(c, str("artist"), 82, 67, GRAY, 117);
    SpeakerPlayer speaker = speaker();
    String local = speaker != null && on("playing") ? speaker.status() : null;
    String status = notice != null ? notice : local != null ? local : str("status");
    label(c, status, 82, 78, good(status) ? GOOD : BAD, 117);
    for (int i = 0; i < 16; i++) {
      int bars = on("playing") && speaker != null ? Math.round(4 * speaker.band(i)) : 0;
      for (int j = 0; j < 4; j++)
        rect(c, 82 + 7 * i, 99 - 3 * j, 5, 2, j >= bars ? 0xff262c33 : j == 3 ? PINK : LILAC);
    }
    int pos = num("time"), duration = num("duration");
    boolean lights = state.has("lights");
    label(c, time(pos) + " / " + time(duration), 82, 105, GRAY, lights ? 68 : 117);
    if (lights) {
      boolean over = area(150, 103, 50, 11, on("edit"), i -> ParlanteClient.send("lights"));
      label(c, "Luces", 152, 105, over ? WHITE : on("lights") ? PINK : GRAY, 31);
      rect(c, 184, 105, 14, 7, 0xff363e46);
      rect(c, on("lights") ? 192 : 185, 106, 5, 5, on("lights") ? PINK : GRAY);
    }
    boolean hot =
        area(
            17,
            116,
            181,
            10,
            on("edit") && duration > 0,
            i -> ParlanteClient.send("seek " + Math.round(i / 180f * duration)));
    int width = duration > 0 ? Math.clamp(Math.round(180f * pos / duration), 0, 180) : 0;
    rect(c, 17, 119, 181, 3, 0xff363e46);
    if (width > 0) rect(c, 17, 119, width, 3, PINK);
    rect(c, 16 + width, 117, 3, 7, hot ? LILAC : WHITE);
  }

  private void queue(DrawContext c) {
    int size = songs.size();
    label(c, "Cola", 218, 54, PINK, 40);
    String count =
        filter.getText().isBlank()
            ? size + (size == 1 ? " canción" : " canciones")
            : shown.size() + " de " + size;
    label(c, count, 439 - textRenderer.getWidth(count), 54, GRAY, 150);

    // Buscador
    rect(c, 216, 65, 224, 14, 0xff101318);
    rect(c, 216, 65, 224, 1, 0xff353b45);
    rect(c, 221, 68, 5, 1, GRAY);
    rect(c, 221, 72, 5, 1, GRAY);
    rect(c, 220, 69, 1, 3, GRAY);
    rect(c, 226, 69, 1, 3, GRAY);
    rect(c, 227, 73, 2, 2, GRAY);
    if (!filter.getText().isEmpty()) {
      boolean hot = area(427, 66, 12, 12, true, i -> filter.setText(""));
      int color = hot ? 0xffff8686 : GRAY;
      for (int i = 0; i < 5; i++) {
        rect(c, 430 + i, 70 + i, 1, 1, color);
        rect(c, 430 + i, 74 - i, 1, 1, color);
      }
    }

    // Lista
    scroll = Math.clamp(scroll, 0, maxScroll());
    if (size == 0) label(c, "Sin canciones", 222, LIST_Y + 4, GRAY, 200);
    else if (shown.isEmpty()) label(c, "Sin resultados", 222, LIST_Y + 4, GRAY, 200);
    for (int r = 0; r < ROWS && scroll + r < shown.size(); r++) {
      int index = shown.get(scroll + r), b = LIST_Y + r * ROW;
      Song song = songs.get(index);
      boolean active = index == num("index");
      // Con el ratón encima, una × a la derecha quita la canción (va antes que la fila al pulsar).
      boolean over = on("edit") && !dragging && mx >= 215 && mx < 432 && my >= b && my < b + ROW;
      boolean remove = over && area(419, b, 13, ROW, true, k -> ParlanteClient.send("remove " + index));
      boolean hot = area(215, b, 217, ROW, on("edit"), k -> ParlanteClient.send("pick " + index));
      if (hot || active) rect(c, 215, b, 217, ROW - 1, hot ? 0xff4c395d : 0xff382944);
      if (active) rect(c, 215, b, 2, ROW - 1, LILAC);
      String number = String.valueOf(index + 1);
      label(c, number, 238 - textRenderer.getWidth(number), b + 2, active ? LILAC : 0xff7d7689, 24);
      String length = song.seconds() > 0 ? time(song.seconds()) : "";
      int end = (over ? 417 : 430) - textRenderer.getWidth(length);
      label(c, length, end, b + 2, GRAY, 40);
      if (over) {
        int color = remove ? 0xffff8686 : 0xff9a92a8;
        for (int i = 0; i < 5; i++) {
          rect(c, 423 + i, b + 3 + i, 1, 1, color);
          rect(c, 423 + i, b + 7 - i, 1, 1, color);
        }
      }
      int left = 243, room = end - 6 - left;
      String title = song.title();
      if (textRenderer.getWidth(title) > room) title = textRenderer.trimToWidth(title, room - 9) + "…";
      int color = active ? LILAC : hot ? WHITE : 0xffe2dcec;
      c.drawTextWithShadow(textRenderer, title, x + left, y + b + 2, color);
      int used = textRenderer.getWidth(title) + 6;
      if (!song.artist().isEmpty() && room - used > 30)
        label(c, song.artist(), left + used, b + 2, 0xff8f879c, room - used);
    }
    if (maxScroll() > 0) {
      int track = ROWS * ROW, thumb = thumb();
      int top = LIST_Y + Math.round((track - thumb) * scroll / (float) maxScroll());
      rect(c, 436, LIST_Y, 3, track, 0xff262c33);
      rect(c, 436, top, 3, thumb, dragging ? WHITE : LILAC);
    }

    // Pie: aleatorio y volver a la canción actual
    rect(c, 216, 194, 224, 1, 0xff353b45);
    boolean hot = area(215, 197, 86, 20, on("edit"), i -> ParlanteClient.send("shuffle"));
    rect(c, 216, 198, 84, 17, hot ? 0xff434956 : 0xff2a2f37);
    label(c, "Aleatorio", 219, 203, WHITE, 55);
    rect(c, 276, 202, 20, 9, 0xff101318);
    rect(c, on("shuffle") ? 286 : 277, 203, 9, 7, on("shuffle") ? LILAC : GRAY);
    boolean current =
        area(
            355,
            197,
            85,
            20,
            size > 0,
            i -> {
              filter.setText("");
              reveal(num("index"));
            });
    rect(c, 356, 198, 84, 17, current ? 0xff434956 : 0xff2a2f37);
    String go = "Ir a la actual";
    label(c, go, 398 - textRenderer.getWidth(go) / 2, 203, size > 0 ? WHITE : 0xff5b6068, 80);
  }

  @Override
  public void render(DrawContext c, int mouseX, int mouseY, float delta) {
    c.getMatrices().pushMatrix();
    c.getMatrices().scale(scale, scale);
    mouseX = Math.round(mouseX / scale);
    mouseY = Math.round(mouseY / scale);
    mx = mouseX - x;
    my = mouseY - y;
    hits.clear();
    sprite(c, "carcasa", 0, 0, W, H);
    boolean exit = area(430, 5, 14, 15, true, i -> close());
    for (int i = 0; i < 7; i++) {
      int color = exit ? 0xffff7878 : WHITE;
      rect(c, 433 + i, 9 + i, 2, 1, color);
      rect(c, 433 + i, 15 - i, 2, 1, color);
    }
    // Separador como el de la carcasa entre el enlace y «Añadir».
    rect(c, 331, 25, 2, 17, 0xff090b0e);
    rect(c, 333, 24, 3, 19, 0xff303135);
    rect(c, 336, 25, 2, 17, 0xff090b0e);
    boolean addHot = area(336, 23, 52, 21, on("edit"), i -> load(true));
    rect(c, 338, 25, 48, 16, addHot ? 0xff593d73 : 0xff39294f);
    rect(c, 339, 25, 46, 1, addHot ? WHITE : on("edit") ? LILAC : 0xff5b5466);
    String add = searching && adding ? "…" : "Añadir";
    label(c, add, 362 - textRenderer.getWidth(add) / 2, 30, on("edit") ? PINK : 0xff6f6880, 46);
    boolean loadHot = area(391, 23, 52, 21, on("edit"), i -> load(false));
    rect(c, 393, 25, 48, 16, loadHot ? 0xff593d73 : 0xff39294f);
    rect(c, 394, 25, 46, 1, loadHot ? WHITE : LILAC);
    String button = searching && !adding ? "…" : on("edit") ? "Cargar" : "Oyente";
    label(c, button, 417 - textRenderer.getWidth(button) / 2, 30, LILAC, 46);
    display(c);
    key(c, 35, "prev");
    key(c, 63, "seek " + Math.max(0, num("time") - 10));
    key(c, 95, "pause");
    key(c, 127, "seek " + (num("time") + 10));
    key(c, 155, "next");
    key(c, 182, "stop");
    meter(c, "Volumen", 183, "volume", 0, 100, LILAC, "%");
    meter(c, "Radio", 201, "radius", 3, num("max"), PINK, " m");
    queue(c);
    super.render(c, mouseX, mouseY, delta);
    c.getMatrices().popMatrix();
  }
}
