import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/**
 * Genera la carcasa y las teclas a resolución nativa. Ejecutar desde la raíz con java
 * tools/Deck.java.
 */
class Deck {
  static final int BLACK = 0x090b0e, BODY = 0x303135, CYAN = 0x6fe6e0, AMBER = 0xffbc55;
  static BufferedImage img;
  static Graphics2D g;

  static void begin(int w, int h) {
    img = new BufferedImage(w, h, 2);
    g = img.createGraphics();
  }

  static void save(String name) throws Exception {
    g.dispose();
    ImageIO.write(
        img,
        "png",
        new File("mod/src/main/resources/assets/viciontparlante/textures/gui/" + name + ".png"));
  }

  static void box(int x, int y, int w, int h, int c) {
    g.setColor(new Color(c));
    g.fillRect(x, y, w, h);
  }

  static void clip(int x, int y, int w, int h, int k, int c) {
    for (int i = 0; i < h; i++) {
      int pad = Math.max(0, k - Math.min(i, h - 1 - i));
      box(x + pad, y + i, w - 2 * pad, 1, c);
    }
  }

  static void well(int x, int y, int w, int h) {
    clip(x, y + 1, w, h, 2, 0x63646a);
    clip(x, y, w, h, 2, BLACK);
    clip(x + 2, y + 2, w - 4, h - 4, 1, 0x15191f);
  }

  static void disc(int x, int y, int r, int c) {
    for (int i = -r; i <= r; i++) {
      int j = (int) Math.sqrt((r + .4) * (r + .4) - i * i);
      box(x - j, y + i, 2 * j + 1, 1, c);
    }
  }

  static void bolt(int x, int y) {
    disc(x, y, 3, BLACK);
    disc(x, y, 2, 0x82838a);
    box(x - 1, y, 3, 1, 0x1a1b22);
  }

  static void speaker(int x, int y, int r) {
    disc(x, y, r, 0x60636b);
    disc(x, y, r - 1, BLACK);
    disc(x, y, r - 3, 0x373940);
    disc(x, y + 1, r - 5, 0x22252a);
    disc(x, y, r / 2, 0x44464f);
    disc(x, y, r / 2 - 1, BLACK);
    disc(x, y, r / 3, 0x252931);
    disc(x - 2, y - 2, Math.max(1, r / 9), 0x686c76);
  }

  static void logo(String word, int x, int color) {
    String letters = "VICONTParle";
    String[] glyphs = {
      "1111110/0000001/1111110",
      "1000001/1111111/1000001",
      "0111110/1000001/1000001",
      "0111110/1000001/0111110",
      "1111111/0100000/0010000/1111111",
      "1000000/1111111/1000000",
      "1111111/1001000/0110000",
      "0111111/1001000/0111111",
      "1111111/1001000/0110111",
      "1111111/0000001/0000001",
      "1111111/1001001/1000001"
    };
    for (char ch : word.toCharArray()) {
      for (String col : glyphs[letters.indexOf(ch)].split("/")) {
        for (int j = 0; j < 7; j++)
          if (col.charAt(j) == '1') {
            box(x, 10 + j, 2, 2, BLACK);
            box(x, 9 + j, 2, 1, j == 0 ? 0xffffff : color);
          }
        x += 2;
      }
      x += 2;
    }
  }

  public static void main(String[] args) throws Exception {
    begin(316, 232);
    clip(0, 0, 316, 232, 7, BLACK);
    clip(1, 1, 314, 229, 6, 0x61636b);
    clip(2, 3, 312, 226, 5, 0x232529);
    clip(5, 5, 306, 221, 4, BODY);
    for (int y = 6; y < 225; y += 2) box(6, y, 304, 1, 0x34363a);
    for (int x : new int[] {2, 306})
      for (int y : new int[] {3, 198}) {
        clip(x, y, 8, 30, 2, BLACK);
        box(x + 1, y + 2, 6, 25, 0x474a50);
        bolt(x + 4, y + 6);
        bolt(x + 4, y + 22);
      }
    for (int x : new int[] {16, 239})
      for (int a = 0; a < 12; a++)
        for (int b = 0; b < 3; b++) {
          int i = x + a * 4 + b % 2 * 2, j = 7 + b * 4;
          box(i, j + 1, 2, 2, 0x626468);
          box(i, j, 2, 2, BLACK);
        }
    for (int i = 0; i < 7; i++) {
      int h = new int[] {4, 8, 12, 6, 10, 6, 4}[i];
      box(85 + i * 3, 13 - h / 2, 2, h, i < 4 ? AMBER : CYAN);
    }
    logo("VICIONT", 110, 0xd6dae1);
    logo("ParlaNTe", 170, AMBER);
    well(12, 23, 236, 21);
    well(251, 23, 52, 21);
    well(11, 49, 193, 80);
    well(211, 49, 94, 170);
    well(11, 134, 193, 35);
    well(11, 174, 193, 45);
    clip(15, 53, 62, 62, 2, 0x545963);
    box(16, 54, 60, 60, BLACK);
    speaker(46, 84, 26);
    for (int i = 0; i < 4; i++) {
      int x = i % 2 == 0 ? 19 : 72, y = i < 2 ? 57 : 110;
      disc(x, y, 1, 0x70727c);
    }
    for (int x = 17; x < 303; x += 5) {
      box(x, 223, 3, 2, BLACK);
      box(x, 225, 3, 1, 0x595a61);
    }
    for (int x : new int[] {18, 196}) {
      bolt(x, 141);
      bolt(x, 161);
    }
    for (int y : new int[] {61, 207}) for (int x : new int[] {208, 307}) box(x, y, 1, 5, 0x797b84);
    save("carcasa");
    for (String name : new String[] {"tecla", "ambar", "luz"}) {
      int c = name.equals("ambar") ? AMBER : name.equals("luz") ? CYAN : 0x7b808c;
      begin(31, 31);
      disc(15, 15, 15, BLACK);
      disc(15, 15, 14, c);
      disc(15, 15, 13, 0x14171d);
      disc(15, 15, 12, 0x5e626b);
      disc(15, 14, 11, 0x373b44);
      disc(15, 17, 9, 0x30333c);
      box(12, 3, 7, 1, 0x9398a2);
      box(11, 27, 9, 1, 0x1d2024);
      save(name);
    }
  }
}
