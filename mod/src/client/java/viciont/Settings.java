package viciont;

import com.mojang.serialization.Codec;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.option.SimpleOption;
import net.minecraft.screen.ScreenTexts;
import net.minecraft.text.Text;

/** Ajustes del jugador: el volumen «Viciont Parlante» del menú Música y sonidos. */
public final class Settings {
  private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("viciontparlante.properties");

  public static final SimpleOption<Double> VOLUME =
      new SimpleOption<>(
          "soundCategory.viciontparlante",
          SimpleOption.emptyTooltip(),
          (prefix, value) ->
              value == 0
                  ? ScreenTexts.composeGenericOptionText(prefix, ScreenTexts.OFF)
                  : Text.translatable("options.percent_value", prefix, (int) Math.round(value * 100)),
          SimpleOption.DoubleSliderCallbacks.INSTANCE,
          Codec.doubleRange(0, 1),
          load(),
          value -> save());

  private Settings() {}

  static float volume() {
    return VOLUME.getValue().floatValue();
  }

  private static double load() {
    try {
      Properties p = new Properties();
      try (var in = Files.newInputStream(FILE)) {
        p.load(in);
      }
      return Math.clamp(Double.parseDouble(p.getProperty("volume", "1")), 0, 1);
    } catch (IOException | RuntimeException e) {
      return 1;
    }
  }

  private static void save() {
    try {
      Properties p = new Properties();
      p.setProperty("volume", Double.toString(VOLUME.getValue()));
      Files.createDirectories(FILE.getParent());
      try (var out = Files.newOutputStream(FILE)) {
        p.store(out, "ViciontParlante");
      }
    } catch (IOException | RuntimeException ignored) {
    }
  }
}
