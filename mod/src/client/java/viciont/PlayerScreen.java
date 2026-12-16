package viciont;

import com.google.gson.*;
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

  private final List<Hit> hits = new ArrayList<>();
  private TextFieldWidget field;
  private JsonObject state = new JsonObject();
  private boolean art, searching;
  private String cover = "", notice;
  private int x, y, mx, my;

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
    x = (width - 316) / 2;
    y = (height - 232) / 2;
    String url = field == null ? "" : field.getText();
    field =
        addDrawableChild(
            new TextFieldWidget(textRenderer, x + 17, y + 30, 226, 12, Text.literal("Enlace")));
    field.setDrawsBackground(false);
    field.setMaxLength(800);
    field.setPlaceholder(Text.literal("Pega un enlace de YouTube, Spotify o MP3"));
    field.setText(url);
    field.setEditable(on("edit"));
    setInitialFocus(field);
  }

  void update(JsonObject state) {
    this.state = state;
    field.setEditable(on("edit"));
    refreshCover();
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

  /** El enlace se resuelve en este PC y el servidor solo recibe la cola resultante. */
  private void load() {
    String link = field.getText().strip();
    String target = str("sp");
    if (!on("edit") || link.isEmpty() || searching || target.isEmpty()) return;
    setFocused(null);
    searching = true;
    notice = "Buscando música…";
    ParlanteClient.send("searching");
    Resolver.get()
        .resolveLink(link)
        .whenComplete(
            (tracks, error) ->
                client.execute(
                    () -> {
                      searching = false;
                      if (error != null || tracks.isEmpty()) {
                        notice = error != null ? Resolver.describe(error) : "Sin canciones públicas";
                        ParlanteClient.send("searchfail");
                        return;
                      }
                      notice = null;
                      ParlanteClient.upload(target, tracks);
                    }));
  }

  @Override
  public boolean keyPressed(KeyInput key) {
    if (field.isFocused() && (key.key() == 257 || key.key() == 335)) {
      load();
      return true;
    }
    return super.keyPressed(key);
  }

  @Override
  public boolean mouseClicked(Click click, boolean twice) {
    if (click.button() == 0) {
      int a = (int) click.x() - x, b = (int) click.y() - y;
      for (Hit h : hits)
        if (h.contains(a, b)) {
          setFocused(null);
          h.action.accept(a - h.x);
          return true;
        }
    }
    return super.mouseClicked(click, twice);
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
    boolean problem =
        !searching && status != null && !status.endsWith("…") && !status.equals(str("status"))
            && !status.equals("Reproduciendo");
    label(c, status, 82, 78, problem ? 0xffff8686 : LILAC, 117);
    for (int i = 0; i < 16; i++) {
      int bars = on("playing") && speaker != null ? Math.round(4 * speaker.band(i)) : 0;
      for (int j = 0; j < 4; j++)
        rect(c, 82 + 7 * i, 99 - 3 * j, 5, 2, j >= bars ? 0xff262c33 : j == 3 ? PINK : LILAC);
    }
    int pos = num("time"), duration = num("duration");
    label(c, time(pos) + " / " + time(duration), 82, 105, GRAY, 117);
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
    int page = num("page"), pages = Math.max(1, (num("size") + 4) / 5);
    label(c, "Cola", 218, 55, PINK, 44);
    String count = "" + num("size");
    label(c, count, 298 - textRenderer.getWidth(count), 55, GRAY, 30);
    rect(c, 217, 65, 82, 1, 0xff353b45);
    if (num("size") == 0) label(c, "Sin canciones", 218, 77, GRAY, 81);
    if (state.has("titles")) {
      JsonArray titles = state.getAsJsonArray("titles");
      for (int i = 0; i < titles.size(); i++) {
        int index = page * 5 + i, b = 68 + i * 21;
        boolean active = index == num("index");
        boolean hot = area(215, b, 86, 21, on("edit"), k -> ParlanteClient.send("pick " + index));
        if (hot || active) rect(c, 215, b, 86, 20, hot ? 0xff4c395d : 0xff382944);
        rect(c, 217, b + 3, 2, 14, active ? LILAC : 0xff394049);
        String title = titles.get(i).getAsString();
        String line = textRenderer.trimToWidth(title, 76);
        if (line.length() < title.length() && line.lastIndexOf(' ') > 4)
          line = line.substring(0, line.lastIndexOf(' '));
        String rest = title.substring(line.length()).strip();
        int color = active ? LILAC : hot ? WHITE : GRAY;
        label(c, line, 223, b + (rest.isEmpty() ? 6 : 1), color, 76);
        if (!rest.isEmpty()) label(c, rest, 223, b + 11, color, 76);
      }
    }
    rect(c, 217, 174, 82, 1, 0xff353b45);
    for (int sign : new int[] {-1, 1}) {
      int a = 258 + sign * 33;
      boolean enabled = page + sign >= 0 && page + sign < pages;
      boolean hot =
          area(a - 9, 176, 19, 16, enabled, i -> ParlanteClient.send("page " + (page + sign)));
      arrow(c, a - 2 * sign, 184, sign, !enabled ? 0xff444951 : hot ? LILAC : WHITE);
    }
    String pagesText = (page + 1) + " / " + pages;
    label(c, pagesText, 258 - textRenderer.getWidth(pagesText) / 2, 180, GRAY, 48);
    boolean hot = area(215, 195, 86, 20, on("edit"), i -> ParlanteClient.send("shuffle"));
    rect(c, 216, 196, 84, 17, hot ? 0xff434956 : 0xff2a2f37);
    label(c, "Aleatorio", 219, 201, WHITE, 55);
    rect(c, 276, 200, 20, 9, 0xff101318);
    rect(c, on("shuffle") ? 286 : 277, 201, 9, 7, on("shuffle") ? LILAC : GRAY);
  }

  @Override
  public void render(DrawContext c, int mouseX, int mouseY, float delta) {
    mx = mouseX - x;
    my = mouseY - y;
    hits.clear();
    sprite(c, "carcasa", 0, 0, 316, 232);
    boolean exit = area(290, 5, 14, 15, true, i -> close());
    for (int i = 0; i < 7; i++) {
      int color = exit ? 0xffff7878 : WHITE;
      rect(c, 293 + i, 9 + i, 2, 1, color);
      rect(c, 293 + i, 15 - i, 2, 1, color);
    }
    boolean loadHot = area(251, 23, 52, 21, on("edit"), i -> load());
    rect(c, 253, 25, 48, 16, loadHot ? 0xff593d73 : 0xff39294f);
    rect(c, 254, 25, 46, 1, loadHot ? WHITE : LILAC);
    label(c, searching ? "…" : on("edit") ? "Cargar" : "Oyente", 259, 30, LILAC, 41);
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
  }
}
