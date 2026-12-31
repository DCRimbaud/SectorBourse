/*
 * 职责：集中提供交易终端当前黑白外观模式的共享 ARGB 色板与对比度安全派生。
 * 数据流：TerminalThemeModeV1 选择深色或浅色预设，所有生产组件和离线预览读取这里激活的同一组字段。
 * 不变量：文字与语义色在各自背景上至少保持 4.5:1 对比度；主操作按钮始终使用蓝色且自动选择可读文字色。
 * 边界：只负责呈现色，不读取业务、存档、语言规则或方向约定；方向交换由 UiTheme 在其上完成。
 * 失败语义：模式为空时立即拒绝；内部对比度修正只在固定表面集合上计算，不静默降低到不可读。
 */
package org.sectorbourse.ui;

import java.util.Objects;

/** 运行时与离屏预览共享的可切换深浅色板。 */
public final class TradingWorkstationPaletteV1 {
  private static final int WHITE = 0xffffffff;
  private static final int BLACK = 0xff000000;
  private static final double TEXT_CONTRAST = 4.5d;
  // 以下蓝色直接取自当前 Starsector 安装的 data/config/settings.json，避免凭印象调成电光蓝。
  private static final int STAR_UI_BUTTON_BG_DARK = 0xff1f5e70; // buttonBgDark [31,94,112]
  private static final int STAR_UI_BUTTON_INSET = 0xff57cafa; // bottomMenuButtonInsetColor
  private static final int STAR_UI_WIDGET_BORDER = 0xff64c8ff; // widgetBorderColorDark

  /** 当前唯一支持的两套完整主题模式。 */
  public static final TerminalThemeModeV1 DEFAULT_MODE = TerminalThemeModeV1.DEFAULT;

  public static int BACKGROUND;
  public static int HEADER;
  public static int NAV;
  public static int PANEL;
  public static int PANEL_ALTERNATE;
  public static int CHART;
  public static int EDGE;
  public static int GRID;
  public static int TEXT;
  public static int MUTED_TEXT;
  public static int ACCENT;
  public static int INFO;
  public static int POSITIVE;
  public static int NEGATIVE;
  public static int WARNING;
  public static int CHART_WARM;
  public static int CHART_MA5;
  public static int CHART_MA10;
  public static int CHART_MA20;

  /** 图表和资产构成使用的辅助分类色，避免第二、第三分类挤占同一蓝色。 */
  public static int CATEGORY_SECONDARY;

  public static int CATEGORY_TERTIARY;

  /** 蓝色主操作按钮填充；它与普通面板色隔离，深色面板下仍能明确表达可执行动作。 */
  public static int ACTION_PRIMARY;

  /** 外壳结构、装甲边与高光同样随黑白模式切换，不允许继续沿用上一模式的静态颜色。 */
  public static int SHELL_CHASSIS;

  public static int SHELL_STRUCTURE_EDGE;
  public static int SHELL_EDGE_LIGHT;
  public static int SHELL_EDGE_GLOW;
  public static int ARMOR_RIM;
  public static int ARMOR_HIGHLIGHT;
  public static int ARMOR_SHADE;
  public static int ARMOR_LIGHT;
  public static int FLOW_LIGHT;
  public static int FLOW_CORE;
  public static int ARMOR_LIGHT_HALO_OUTER;
  public static int ARMOR_LIGHT_HALO_INNER;
  public static int HEADER_CARD;

  /**
   * 独立装饰强调色阶：只服务已批准页面的结构切面、角部体块和局部色场。
   *
   * <p>浅色主题采用暖橙/琥珀且全部预合成成不透明色，避免低透明橙叠白后发灰；深色主题单独 设计为低明度冷青蓝，不做浅色反相。它们与 warning、positive、negative 等语义
   * token 完全 隔离，卡片装饰不得再读取指标语义色。
   */
  public static int DECOR_ACCENT_SOFT;

  public static int DECOR_ACCENT;
  public static int DECOR_ACCENT_STRONG;
  public static int DECOR_ON_ACCENT;

  private static volatile TerminalThemeModeV1 activeMode = DEFAULT_MODE;

  static {
    activateMode(DEFAULT_MODE);
  }

  private TradingWorkstationPaletteV1() {}

  /** 切换全局共享色板；调用方必须在构建或重绘任何终端节点前完成。 */
  public static synchronized void activateMode(TerminalThemeModeV1 mode) {
    TerminalThemeModeV1 checked = Objects.requireNonNull(mode, "mode");
    if (checked == TerminalThemeModeV1.DARK) {
      applyDark();
    } else {
      applyLight();
    }
    activeMode = checked;
  }

  public static TerminalThemeModeV1 activeMode() {
    return activeMode;
  }

  private static void applyDark() {
    BACKGROUND = 0xff0d1014;
    HEADER = 0xff15191f;
    NAV = 0xff101318;
    PANEL = 0xff191d23;
    PANEL_ALTERNATE = 0xff21262e;
    CHART = 0xff14181e;
    EDGE = ensureOnSurfaces(0xff4a5462, new int[] {PANEL, PANEL_ALTERNATE, CHART}, 3.8d);
    GRID = 0xff2b333d;

    int[] textSurfaces = {BACKGROUND, HEADER, NAV, PANEL, PANEL_ALTERNATE, CHART, 0xff1f242c};
    TEXT = ensureOnSurfaces(chooseInk(PANEL), textSurfaces, TEXT_CONTRAST);
    MUTED_TEXT = ensureOnSurfaces(mixRgb(TEXT, PANEL, 0.30f), textSurfaces, TEXT_CONTRAST);
    ACCENT = ensureOnSurfaces(STAR_UI_BUTTON_INSET, textSurfaces, TEXT_CONTRAST);
    INFO = ensureOnSurfaces(STAR_UI_WIDGET_BORDER, textSurfaces, TEXT_CONTRAST);
    POSITIVE = ensureOnSurfaces(0xff76d59b, textSurfaces, TEXT_CONTRAST);
    NEGATIVE = ensureOnSurfaces(0xffff7d86, textSurfaces, TEXT_CONTRAST);
    WARNING = ensureOnSurfaces(0xffe0c384, textSurfaces, TEXT_CONTRAST);

    CHART_WARM = ensureContrast(0xffe0c384, CHART, TEXT_CONTRAST);
    CHART_MA5 = ensureContrast(0xffe2dda0, CHART, TEXT_CONTRAST);
    CHART_MA10 = ensureContrast(0xff64c8ff, CHART, TEXT_CONTRAST);
    CHART_MA20 = ensureContrast(0xffd19bea, CHART, TEXT_CONTRAST);
    CATEGORY_SECONDARY = ensureOnSurfaces(0xff82a8ee, new int[] {PANEL, PANEL_ALTERNATE}, 3.2d);
    CATEGORY_TERTIARY = ensureOnSurfaces(0xff4cc4c8, new int[] {PANEL, PANEL_ALTERNATE}, 3.2d);

    // 只在主操作与选中态使用原版青色实体；未选中控件保持石墨蓝黑，避免整屏发绿。
    ACTION_PRIMARY = ensureContrast(STAR_UI_BUTTON_BG_DARK, WHITE, TEXT_CONTRAST);

    SHELL_CHASSIS = 0xff07090c;
    SHELL_STRUCTURE_EDGE = 0xff2b323b;
    SHELL_EDGE_LIGHT = ACCENT;
    SHELL_EDGE_GLOW = withAlpha(ACCENT, 0x44);
    ARMOR_RIM = 0xff303741;
    ARMOR_HIGHLIGHT = 0xffe8f1fb;
    ARMOR_SHADE = 0xff0b0d11;
    ARMOR_LIGHT = mixRgb(ACCENT, PANEL, 0.22f);
    FLOW_LIGHT = mixRgb(ACCENT, WHITE, 0.24f);
    FLOW_CORE = mixRgb(ACCENT, WHITE, 0.72f);
    ARMOR_LIGHT_HALO_OUTER = withAlpha(ACCENT, 0x24);
    ARMOR_LIGHT_HALO_INNER = withAlpha(ACCENT, 0x70);
    HEADER_CARD = 0xff1f242c;
    DECOR_ACCENT_SOFT = 0xff14313f;
    DECOR_ACCENT = 0xff1b4860;
    DECOR_ACCENT_STRONG = 0xff24637f;
    DECOR_ON_ACCENT =
        ensureContrast(chooseInk(DECOR_ACCENT_STRONG), DECOR_ACCENT_STRONG, TEXT_CONTRAST);
  }

  private static void applyLight() {
    BACKGROUND = 0xffeef4f9;
    HEADER = 0xffffffff;
    NAV = 0xfff5f9fd;
    PANEL = 0xffffffff;
    PANEL_ALTERNATE = 0xffedf4fa;
    CHART = 0xffffffff;
    EDGE = ensureOnSurfaces(0xff7896ae, new int[] {PANEL, PANEL_ALTERNATE, CHART}, 4.2d);
    GRID = 0xffd3e1ec;

    int[] textSurfaces = {BACKGROUND, HEADER, NAV, PANEL, PANEL_ALTERNATE, CHART, 0xffeef5fb};
    TEXT = ensureOnSurfaces(chooseInk(PANEL), textSurfaces, TEXT_CONTRAST);
    MUTED_TEXT = ensureOnSurfaces(mixRgb(TEXT, PANEL, 0.32f), textSurfaces, TEXT_CONTRAST);
    ACCENT = ensureOnSurfaces(STAR_UI_BUTTON_BG_DARK, textSurfaces, TEXT_CONTRAST);
    INFO = ensureOnSurfaces(0xff0f617e, textSurfaces, TEXT_CONTRAST);
    POSITIVE = ensureOnSurfaces(0xff146b46, textSurfaces, TEXT_CONTRAST);
    NEGATIVE = ensureOnSurfaces(0xffa63735, textSurfaces, TEXT_CONTRAST);
    WARNING = ensureOnSurfaces(0xff7d4304, textSurfaces, TEXT_CONTRAST);

    CHART_WARM = ensureContrast(0xff9a5208, CHART, TEXT_CONTRAST);
    CHART_MA5 = ensureContrast(0xff9a5208, CHART, TEXT_CONTRAST);
    CHART_MA10 = ensureContrast(0xff1d56c7, CHART, TEXT_CONTRAST);
    CHART_MA20 = ensureContrast(0xff6d32c5, CHART, TEXT_CONTRAST);
    CATEGORY_SECONDARY = 0xffc6d2ef;
    CATEGORY_TERTIARY = 0xff0f7f83;
    ACTION_PRIMARY = ensureContrast(STAR_UI_BUTTON_BG_DARK, WHITE, TEXT_CONTRAST);

    SHELL_CHASSIS = 0xff091725;
    SHELL_STRUCTURE_EDGE = 0xff223b54;
    SHELL_EDGE_LIGHT = 0xff58b6df;
    SHELL_EDGE_GLOW = withAlpha(SHELL_EDGE_LIGHT, 0x38);
    ARMOR_RIM = 0xffdbe7f0;
    ARMOR_HIGHLIGHT = 0xffffffff;
    ARMOR_SHADE = 0xff89a2b8;
    ARMOR_LIGHT = 0xff58c6e7;
    FLOW_LIGHT = 0xff4fb8e8;
    FLOW_CORE = 0xffe6f9ff;
    ARMOR_LIGHT_HALO_OUTER = withAlpha(ARMOR_LIGHT, 0x20);
    ARMOR_LIGHT_HALO_INNER = withAlpha(ARMOR_LIGHT, 0x66);
    HEADER_CARD = 0xffeef5fb;
    // 浅色主题使用冷蓝装甲三档：与白色船体、深海军蓝结构缝和原版蓝色按钮保持同一色系。
    // 旧暖橙角块与冷白面板割裂，已经退出装饰 token；警告色仍独立保留为 WARNING。
    DECOR_ACCENT_SOFT = 0xffdcebf5;
    DECOR_ACCENT = 0xff9ec9df;
    DECOR_ACCENT_STRONG = 0xff2d6f8f;
    DECOR_ON_ACCENT =
        ensureContrast(chooseInk(DECOR_ACCENT_STRONG), DECOR_ACCENT_STRONG, TEXT_CONTRAST);
  }

  /** 返回给定实心表面最适合的黑色或白色文字；严格选择对比度更高的一侧。 */
  public static int chooseInk(int backgroundArgb) {
    double white = contrastRatio(WHITE, backgroundArgb);
    double black = contrastRatio(BLACK, backgroundArgb);
    return white >= black ? 0xfff3f6fa : 0xff0a0c0f;
  }

  /**
   * 把前景色向黑或白调整到至少达到指定对比度。
   *
   * <p>只改变亮度方向，不替换色相；因此蓝色按钮即使需要加深也仍是蓝色。输入本身已达标时原样返回。
   */
  public static int ensureContrast(int foregroundArgb, int backgroundArgb, double minimum) {
    if (!Double.isFinite(minimum) || minimum < 1d || minimum > 21d) {
      throw new IllegalArgumentException("minimum contrast must be in [1,21]");
    }
    int opaqueForeground = 0xff000000 | (foregroundArgb & 0x00ffffff);
    int opaqueBackground = 0xff000000 | (backgroundArgb & 0x00ffffff);
    if (contrastRatio(opaqueForeground, opaqueBackground) >= minimum) {
      return opaqueForeground;
    }
    int target = relativeLuminance(opaqueBackground) < 0.45d ? 0xfff8fbff : 0xff06080a;
    int low = 0;
    int high = 1000;
    int best = target;
    while (low <= high) {
      int middle = (low + high) >>> 1;
      int candidate = mixRgb(opaqueForeground, target, middle / 1000f);
      if (contrastRatio(candidate, opaqueBackground) >= minimum) {
        best = candidate;
        high = middle - 1;
      } else {
        low = middle + 1;
      }
    }
    return best;
  }

  /** 同一前景需要在多个相近表面上可读时，逐面修正并复验，避免一次修正破坏另一表面。 */
  private static int ensureOnSurfaces(int foregroundArgb, int[] surfaces, double minimum) {
    int result = 0xff000000 | (foregroundArgb & 0x00ffffff);
    for (int pass = 0; pass < 4; pass++) {
      boolean changed = false;
      for (int surface : surfaces) {
        int adjusted = ensureContrast(result, surface, minimum);
        changed |= adjusted != result;
        result = adjusted;
      }
      if (!changed) {
        break;
      }
    }
    for (int surface : surfaces) {
      if (contrastRatio(result, surface) + 0.0001d < minimum) {
        throw new IllegalStateException("palette contrast adjustment did not converge");
      }
    }
    return result;
  }

  /** 线性 RGB 混合；零比例返回第一色，一比例返回第二色。 */
  public static int mixRgb(int firstArgb, int secondArgb, float amount) {
    float ratio = Math.max(0f, Math.min(1f, amount));
    int red =
        Math.round(
            ((firstArgb >>> 16) & 0xff) * (1f - ratio) + ((secondArgb >>> 16) & 0xff) * ratio);
    int green =
        Math.round(((firstArgb >>> 8) & 0xff) * (1f - ratio) + ((secondArgb >>> 8) & 0xff) * ratio);
    int blue = Math.round((firstArgb & 0xff) * (1f - ratio) + (secondArgb & 0xff) * ratio);
    int alpha =
        Math.round(
            ((firstArgb >>> 24) & 0xff) * (1f - ratio) + ((secondArgb >>> 24) & 0xff) * ratio);
    return (alpha << 24) | (red << 16) | (green << 8) | blue;
  }

  /** 保留 RGB，仅替换 alpha，供外壳辉光和光晕令牌复用。 */
  public static int withAlpha(int rgbOrArgb, int alphaByte) {
    return ((alphaByte & 0xff) << 24) | (rgbOrArgb & 0x00ffffff);
  }

  /** 与对比度门禁一致的 WCAG 相对亮度计算。 */
  public static double relativeLuminance(int argb) {
    double red = linearize((argb >>> 16) & 0xff);
    double green = linearize((argb >>> 8) & 0xff);
    double blue = linearize(argb & 0xff);
    return 0.2126d * red + 0.7152d * green + 0.0722d * blue;
  }

  /** 返回两个不透明色的 WCAG 对比度；alpha 不参与。 */
  public static double contrastRatio(int firstArgb, int secondArgb) {
    double first = relativeLuminance(firstArgb);
    double second = relativeLuminance(secondArgb);
    double lighter = Math.max(first, second);
    double darker = Math.min(first, second);
    return (lighter + 0.05d) / (darker + 0.05d);
  }

  private static double linearize(int channel) {
    double normalized = channel / 255.0d;
    return normalized <= 0.03928d
        ? normalized / 12.92d
        : Math.pow((normalized + 0.055d) / 1.055d, 2.4d);
  }
}
