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
  private static final int MINT = 0xff99ef94,
      PURPLE = 0xffbc8aff,
      WHITE = 0xfff4efff,
      GRAY = 0xffbcb6cb;

  private record Hit(int x, int y, int w, int h, IntConsumer action) {
    boolean contains(int a, int b) {
      return a >= x && a < x + w && b >= y && b < y + h;
    }
  }

  private final List<Hit> hits = new ArrayList<>();
  private TextFieldWidget field;
  private JsonObject state = new JsonObject();
  private boolean art, unavailable;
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
    x = (width - 312) / 2;
    y = (height - 222) / 2;
    String url = field == null ? "" : field.getText();
    field =
        addDrawableChild(
            new TextFieldWidget(textRenderer, x + 10, y + 26, 235, 18, Text.literal("Enlace")));
    field.setMaxLength(800);
    field.setPlaceholder(Text.literal("Pega un enlace de YouTube o Spotify"));
    field.setText(url);
    field.setEditable(on("edit"));
    setInitialFocus(field);
  }

  void update(JsonObject state, boolean unavailable) {
    this.state = state;
    this.unavailable = unavailable;
    field.setEditable(on("edit"));
    if (state.has("cover")) {
      clearArt();
      if (!str("cover").isEmpty()) {
        try {
          byte[] png = Base64.getDecoder().decode(str("cover"));
          var header = java.nio.ByteBuffer.wrap(png);
          if (png.length < 24
              || header.getLong() != 0x89504e470d0a1a0aL
              || header.getInt(16) != 72
              || header.getInt(20) != 72) return;
          client
              .getTextureManager()
              .registerTexture(
                  COVER, new NativeImageBackedTexture(() -> "Portada", NativeImage.read(png)));
          art = true;
        } catch (Exception ignored) {
        }
      }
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

  private void load() {
    if (on("edit") && !field.getText().isBlank()) {
      ParlanteClient.send("load " + field.getText().strip());
      setFocused(null);
    }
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

  private void button(DrawContext c, String text, int a, int b, int w, int color, Runnable act) {
    Hit h = new Hit(a, b, w, 16, i -> act.run());
    hits.add(h);
    boolean hot = h.contains(mx, my);
    rect(c, a, b + 1, w, 15, 0xff06060a);
    rect(c, a + 1, b, w - 2, 15, hot ? 0xff55436e : 0xff322d40);
    rect(c, a + 2, b, w - 4, 1, hot ? color : 0xff605573);
    label(c, text, a + (w - textRenderer.getWidth(text)) / 2, b + 4, color, w);
  }

  private void bar(
      DrawContext c, int a, int b, int w, int value, int max, String command, int color) {
    rect(c, a, b, w, 4, 0xff423d4d);
    if (max <= 0) return;
    int amount = (int) (Math.clamp(value / (double) max, 0, 1) * w);
    rect(c, a, b, amount, 4, color);
    rect(c, a + Math.max(0, amount - 2), b - 1, 2, 6, WHITE);
    hits.add(
        new Hit(
            a,
            b - 3,
            w,
            10,
            i -> ParlanteClient.send(command + " " + Math.round(i * max / (float) (w - 1)))));
  }

  private String time(int seconds) {
    return "%d:%02d".formatted(seconds / 60, seconds % 60);
  }

  @Override
  public void render(DrawContext c, int mouseX, int mouseY, float delta) {
    mx = mouseX - x;
    my = mouseY - y;
    hits.clear();
    rect(c, 0, 3, 312, 216, 0xff65606c);
    rect(c, 3, 0, 306, 222, 0xff65606c);
    rect(c, 2, 4, 308, 214, 0xff131219);
    rect(c, 4, 2, 304, 218, 0xff131219);
    for (int i = 0; i < 4; i++) {
      int a = i % 2 == 0 ? 3 : 297, b = i < 2 ? 2 : 208, color = i == 0 || i == 3 ? MINT : PURPLE;
      rect(c, a, b, 12, 2, color);
      rect(c, a, b, 2, 11, color);
      rect(c, a, b + 9, 9, 2, color);
      rect(c, a + 7, b + 5, 2, 5, color);
      rect(c, a + 5, b + 5, 4, 2, color);
    }
    label(c, "VICIONT", 19, 10, PURPLE, 56);
    label(c, "PARLANTE", 70, 10, MINT, 62);
    label(c, on("edit") ? "ONEBLOCK" : "Solo escucha", 206, 10, GRAY, 76);
    button(c, "×", 280, 6, 16, 0xffff9baf, this::close);
    button(c, "Cargar", 248, 27, 54, MINT, this::load);
    rect(c, 10, 51, 72, 72, 0xff282235);
    if (art)
      c.drawTexture(RenderPipelines.GUI_TEXTURED, COVER, x + 10, y + 51, 0, 0, 72, 72, 72, 72);
    else
      for (int i = 0; i < 9; i++) {
        int h = new int[] {8, 16, 28, 19, 40, 27, 15, 22, 8}[i];
        rect(c, 20 + i * 6, 87 - h / 2, 4, h, i % 2 == 0 ? MINT : PURPLE);
      }
    label(c, num("size") == 0 ? "Tu música" : str("title"), 90, 53, WHITE, 211);
    label(c, str("artist"), 90, 65, GRAY, 211);
    label(
        c,
        unavailable ? "Sin salida de audio" : str("status"),
        90,
        78,
        unavailable ? 0xffff9999 : MINT,
        139);
    String clock = time(num("time")) + " / " + time(num("duration"));
    label(c, clock, 302 - textRenderer.getWidth(clock), 78, GRAY, 82);
    bar(c, 90, 93, 211, num("time"), num("duration"), "seek", PURPLE);
    button(c, "|<", 90, 105, 23, WHITE, () -> ParlanteClient.send("prev"));
    button(c, "-10", 115, 105, 28, GRAY, () -> ParlanteClient.send("seek " + (num("time") - 10)));
    button(
        c,
        on("playing") ? "Pausa" : "Play",
        145,
        105,
        44,
        MINT,
        () -> ParlanteClient.send("pause"));
    button(c, "+10", 191, 105, 28, GRAY, () -> ParlanteClient.send("seek " + (num("time") + 10)));
    button(c, ">|", 221, 105, 23, WHITE, () -> ParlanteClient.send("next"));
    button(c, "Parar", 246, 105, 55, 0xffffa0a8, () -> ParlanteClient.send("stop"));
    label(c, "Vol. " + num("volume") + "%", 10, 131, WHITE, 59);
    bar(c, 69, 133, 82, num("volume"), 100, "volume", MINT);
    label(c, "Radio " + num("radius") + " m", 161, 131, WHITE, 64);
    bar(c, 226, 133, 75, num("radius"), num("max"), "radius", PURPLE);
    rect(c, 10, 144, 292, 1, 0xff454153);
    label(c, "Cola · " + num("size"), 11, 152, PURPLE, 95);
    button(
        c,
        "Aleatorio",
        112,
        148,
        69,
        on("shuffle") ? MINT : GRAY,
        () -> ParlanteClient.send("shuffle"));
    button(c, "<", 205, 148, 23, WHITE, () -> ParlanteClient.send("page " + (num("page") - 1)));
    label(c, (num("page") + 1) + " / " + Math.max(1, (num("size") + 4) / 5), 234, 152, WHITE, 42);
    button(c, ">", 279, 148, 22, WHITE, () -> ParlanteClient.send("page " + (num("page") + 1)));
    if (state.has("titles")) {
      JsonArray titles = state.getAsJsonArray("titles");
      for (int i = 0; i < titles.size(); i++) {
        int idx = num("page") * 5 + i, b = 165 + i * 10;
        Hit h = new Hit(15, b, 282, 10, n -> ParlanteClient.send("pick " + idx));
        hits.add(h);
        if (h.contains(mx, my)) rect(c, 15, b, 282, 10, 0xff362845);
        label(
            c,
            (idx + 1) + ". " + titles.get(i).getAsString(),
            18,
            b + 1,
            idx == num("index") ? MINT : GRAY,
            276);
      }
    }
    super.render(c, mouseX, mouseY, delta);
  }
}
