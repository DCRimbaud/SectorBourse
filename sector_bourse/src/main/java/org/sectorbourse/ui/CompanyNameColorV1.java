/*
 * 职责：把观察层捕获的 FactionAPI ARGB 与玩家预设解析为可绘制的公司名文本色。
 * 边界：只看当前势力身份和本次显示设置；不维护势力颜色映射，不修改存档或业务状态。
 * 失败语义：未知势力、空值或全透明色回退到主题正文色；半透明色保留 RGB 并归一为不透明，
 * 避免文本颜色随 alpha 消失。过浅颜色在浅色工作台表面上统一校正亮度和饱和度，
 * 保留原始色相并确保正文对比度可读。
 */
package org.sectorbourse.ui;

import java.util.Map;
import java.util.Objects;

/** 公司名文本色的纯函数解析器。 */
public final class CompanyNameColorV1 {
  private static final int LIGHT_SURFACE_RGB = 0x00dbe6ff;
  // 正常字号在纯白/浅色面板上采用更稳妥的 6:1 对比度，避免阈值边缘仍显得发灰发浅。
  private static final double MINIMUM_CONTRAST_RATIO = 6.0d;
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
    int fallback = opaque(fallbackTextArgb);
    if (factionId == null) {
      return fallback;
    }
    String checked = factionId.trim();
    if (checked.isEmpty()) {
      return fallback;
    }
    if (PLAYER_FACTION_ID.equals(checked)) {
      return correctForLightSurface(opaque(playerPreset.argb()));
    }
    Integer runtime = runtimeColorsById == null ? null : runtimeColorsById.get(checked);
    return normalizeRuntimeColor(runtime, fallback);
  }

  /** 归一运行时颜色；全透明或缺失回退，其余强制不透明并校正浅色背景可读性。 */
  public static int normalizeRuntimeColor(Integer runtimeArgb, int fallbackTextArgb) {
    int fallback = opaque(fallbackTextArgb);
    if (runtimeArgb == null) {
      return fallback;
    }
    int raw = runtimeArgb.intValue();
    int alpha = (raw >>> 24) & 0xff;
    if (alpha == 0) {
      return fallback;
    }
    return correctForLightSurface(opaque(raw));
  }

  /**
   * 将不透明颜色校正到浅色工作台表面的可读色域。
   *
   * <p>保留色相；有色颜色提高最低饱和度，接近白色的颜色压暗到对比度阈值。已经满足条件的 深色保持不变，避免无意义地改变原有势力语义色。
   */
  public static int correctForLightSurface(int opaqueArgb) {
    int rgb = opaqueArgb & 0x00ffffff;
    float[] hsb = rgbToHsb(rgb);
    float hue = hsb[0];
    float saturation =
        hsb[1] > NEAR_GRAY_SATURATION ? Math.max(hsb[1], MINIMUM_COLOR_SATURATION) : hsb[1];
    float brightness = hsb[2];
    int candidate = hsbRgb(hue, saturation, brightness);
    if (meetsContrast(candidate)) {
      return candidate;
    }
    float low = 0f;
    float high = brightness;
    for (int iteration = 0; iteration < 18; iteration++) {
      float middle = (low + high) * 0.5f;
      if (meetsContrast(hsbRgb(hue, saturation, middle))) {
        low = middle;
      } else {
        high = middle;
      }
    }
    return hsbRgb(hue, saturation, low);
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

  private static boolean meetsContrast(int foregroundArgb) {
    double foreground = relativeLuminance(foregroundArgb);
    double background = relativeLuminance(LIGHT_SURFACE_RGB);
    double lighter = Math.max(foreground, background);
    double darker = Math.min(foreground, background);
    return (lighter + 0.05d) / (darker + 0.05d) >= MINIMUM_CONTRAST_RATIO;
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
