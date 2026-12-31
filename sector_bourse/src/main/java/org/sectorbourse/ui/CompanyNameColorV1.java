/*
 * 职责：把观察层捕获的 FactionAPI ARGB 与玩家预设解析为可绘制的公司名文本色。
 * 边界：只看当前势力身份和本次显示设置；不维护势力颜色映射，不修改存档或业务状态。
 * 失败语义：未知势力、空值或全透明色回退到主题正文色；半透明色保留 RGB 并归一为不透明，
 * 避免文本颜色随 alpha 消失。显示色按当前主题的全部主要面板统一计算亮度与饱和度，
 * 浅色模式压暗、深色模式提亮，保留原始色相并确保公司名具有足够对比度。
 */
package org.sectorbourse.ui;

import java.util.Map;
import java.util.Objects;

/** 公司名文本色的纯函数解析器。 */
public final class CompanyNameColorV1 {
  private static final int PURE_WHITE = 0xffffffff;
  private static final int[] LIGHT_PALETTE_SURFACES = {
    PURE_WHITE, 0xffeef4f9, 0xfff5f9fd, 0xffedf4fa, 0xffdbe6ff
  };
  // 公司名比普通说明文字更强调识别度，按 WCAG AAA 的 7:1 在全部当前主题表面上计算。
  private static final double MINIMUM_CONTRAST_RATIO = 7.0d;
  private static final float NEAR_GRAY_SATURATION = 0.05f;
  private static final float MINIMUM_COLOR_SATURATION = 0.45f;

  /** 游戏 FactionAPI.isPlayerFaction() 对应的稳定势力标识。 */
  public static final String PLAYER_FACTION_ID = "player";

  /** 内容模型未显式携带公司名颜色时使用的哨兵值。 */
  public static final int UNSET_ARGB = 0;

  private CompanyNameColorV1() {}

  /**
   * 解析一个公司名的文本色。
   *
   * @param factionId 公司所属势力的稳定 ID
   * @param runtimeColorsById 本次观察从 FactionAPI 捕获的 ARGB 颜色
   * @param playerPreset 玩家势力预设色
   * @param fallbackTextArgb 未知或透明色的主题正文色
   */
  public static int resolve(
      String factionId,
      Map<String, Integer> runtimeColorsById,
      PlayerFactionColorPresetV1 playerPreset,
      int fallbackTextArgb) {
    Objects.requireNonNull(playerPreset, "playerPreset");
    int fallback = correctForCurrentPalette(opaque(fallbackTextArgb));
    if (factionId == null) {
      return fallback;
    }
    String checked = factionId.trim();
    if (checked.isEmpty()) {
      return fallback;
    }
    if (PLAYER_FACTION_ID.equals(checked)) {
      return correctForCurrentPalette(opaque(playerPreset.argb()));
    }
    Integer runtime = runtimeColorsById == null ? null : runtimeColorsById.get(checked);
    return normalizeRuntimeColor(runtime, fallback);
  }

  /** 归一运行时颜色；全透明或缺失回退，其余强制不透明并校正浅色背景可读性。 */
  public static int normalizeRuntimeColor(Integer runtimeArgb, int fallbackTextArgb) {
    int fallback = correctForCurrentPalette(opaque(fallbackTextArgb));
    if (runtimeArgb == null) {
      return fallback;
    }
    int raw = runtimeArgb.intValue();
    int alpha = (raw >>> 24) & 0xff;
    if (alpha == 0) {
      return fallback;
    }
    return correctForCurrentPalette(opaque(raw));
  }

  /**
   * 将不透明颜色校正到当前深浅主题所有主要面板的可读色域。
   *
   * <p>保留原色相；浅色面板向黑色方向压暗，深色面板向白色方向提亮，直到在背景、顶栏、导航、 主面板、交替行和图表表面都达到 7:1。该方法不缓存模式，主题切换后调用会立即得到新结果。
   */
  public static int correctForCurrentPalette(int opaqueArgb) {
    return correctForBackgrounds(opaqueArgb, activePaletteSurfaces());
  }

  /** 兼容需要显式验证纯白面板的调用方；显示路径统一走 {@link #correctForCurrentPalette(int)}。 */
  public static int correctForLightSurface(int opaqueArgb) {
    return correctForBackgrounds(opaqueArgb, LIGHT_PALETTE_SURFACES);
  }

  static int[] activePaletteSurfaces() {
    return new int[] {
      TradingWorkstationPaletteV1.BACKGROUND,
      TradingWorkstationPaletteV1.HEADER,
      TradingWorkstationPaletteV1.NAV,
      TradingWorkstationPaletteV1.PANEL,
      TradingWorkstationPaletteV1.PANEL_ALTERNATE,
      TradingWorkstationPaletteV1.CHART
    };
  }

  static int correctForBackgrounds(int opaqueArgb, int... backgrounds) {
    if (backgrounds == null || backgrounds.length == 0) {
      throw new IllegalArgumentException("at least one text background is required");
    }
    int rgb = opaqueArgb & 0x00ffffff;
    float[] hsb = rgbToHsb(rgb);
    float hue = hsb[0];
    float saturation =
        hsb[1] > NEAR_GRAY_SATURATION ? Math.max(hsb[1], MINIMUM_COLOR_SATURATION) : hsb[1];
    float brightness = hsb[2];
    int candidate = hsbRgb(hue, saturation, brightness);
    int result = candidate;
    for (int pass = 0; pass < 5; pass++) {
      boolean changed = false;
      for (int background : backgrounds) {
        int adjusted =
            TradingWorkstationPaletteV1.ensureContrast(
                result, background, MINIMUM_CONTRAST_RATIO + 0.03d);
        changed |= adjusted != result;
        result = adjusted;
      }
      if (!changed) {
        break;
      }
    }
    if (!meetsContrast(result, backgrounds)) {
      throw new IllegalStateException("company-name contrast correction did not converge");
    }
    return result;
  }

  private static int hsbRgb(float hue, float saturation, float brightness) {
    float scaled = hue * 6f;
    int sector = ((int) Math.floor(scaled)) % 6;
    if (sector < 0) {
      sector += 6;
    }
    float fraction = scaled - (float) Math.floor(scaled);
    float low = brightness * (1f - saturation);
    float falling = brightness * (1f - saturation * fraction);
    float rising = brightness * (1f - saturation * (1f - fraction));
    float red;
    float green;
    float blue;
    switch (sector) {
      case 0:
        red = brightness;
        green = rising;
        blue = low;
        break;
      case 1:
        red = falling;
        green = brightness;
        blue = low;
        break;
      case 2:
        red = low;
        green = brightness;
        blue = rising;
        break;
      case 3:
        red = low;
        green = falling;
        blue = brightness;
        break;
      case 4:
        red = rising;
        green = low;
        blue = brightness;
        break;
      default:
        red = brightness;
        green = low;
        blue = falling;
        break;
    }
    return 0xff000000 | (channelByte(red) << 16) | (channelByte(green) << 8) | channelByte(blue);
  }

  private static float[] rgbToHsb(int rgb) {
    int red = (rgb >>> 16) & 0xff;
    int green = (rgb >>> 8) & 0xff;
    int blue = rgb & 0xff;
    int maximum = Math.max(red, Math.max(green, blue));
    int minimum = Math.min(red, Math.min(green, blue));
    float brightness = maximum / 255f;
    if (maximum == 0) {
      return new float[] {0f, 0f, 0f};
    }
    float delta = (maximum - minimum) / 255f;
    float saturation = delta / brightness;
    float hue;
    if (delta == 0f) {
      hue = 0f;
    } else if (maximum == red) {
      hue = ((green - blue) / 255f / delta) % 6f;
    } else if (maximum == green) {
      hue = ((blue - red) / 255f / delta) + 2f;
    } else {
      hue = ((red - green) / 255f / delta) + 4f;
    }
    hue /= 6f;
    if (hue < 0f) {
      hue += 1f;
    }
    return new float[] {hue, saturation, brightness};
  }

  private static int channelByte(float channel) {
    int value = Math.round(channel * 255f);
    return Math.max(0, Math.min(255, value));
  }

  private static boolean meetsContrast(int foregroundArgb, int[] backgrounds) {
    double foreground = relativeLuminance(foregroundArgb);
    for (int backgroundArgb : backgrounds) {
      double background = relativeLuminance(backgroundArgb);
      double lighter = Math.max(foreground, background);
      double darker = Math.min(foreground, background);
      // HSB 浮点结果最终会量化到 8 位通道，保留极小余量，避免 6.999 在舍入后跌破 7:1。
      if ((lighter + 0.05d) / (darker + 0.05d) < MINIMUM_CONTRAST_RATIO + 0.03d) {
        return false;
      }
    }
    return true;
  }

  private static double relativeLuminance(int opaqueArgb) {
    double red = linearChannel((opaqueArgb >>> 16) & 0xff);
    double green = linearChannel((opaqueArgb >>> 8) & 0xff);
    double blue = linearChannel(opaqueArgb & 0xff);
    return 0.2126d * red + 0.7152d * green + 0.0722d * blue;
  }

  private static double linearChannel(int value) {
    double channel = value / 255d;
    return channel <= 0.04045d ? channel / 12.92d : Math.pow((channel + 0.055d) / 1.055d, 2.4d);
  }

  private static int opaque(int argb) {
    return 0xff000000 | (argb & 0x00ffffff);
  }
}
