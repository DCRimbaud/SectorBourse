/*
 * 职责：定义 Bourse Graphite 颜色、字体、尺寸、边框和数字格式的不可变 token。
 * 输入/输出：宿主 Source 输出已解析 UiTheme；组件只读 token，不解析资源。
 * 边界：主题资源加载必须在首次 paint 之前完成；locale 文本和业务数值不进入 theme 计算。
 * 失败语义：Source 返回空、主题标识为空或版本非正时拒绝使用。
 * 绘制例外：活动方向色只持有冻结主题实例，不引用业务、存档或会话对象；会话安装与关闭时复位为国际默认。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;
import org.sectorbourse.ui.TerminalThemeModeV1;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;
import org.sectorbourse.uireadmodel.PriceDirectionColorConvention;

/** 在组件树外解析完成、供绘制阶段只读消费的不可变主题。 */
public final class UiTheme {
  /** 冻结的 Bourse Graphite 主题标识。 */
  public static final String BOURSE_GRAPHITE = "bourse-graphite";

  /** 当前主题结构版本。 */
  public static final int DEFAULT_SCHEMA_VERSION = 1;

  /** 宿主在首次绘制前完成解析的外部主题来源。 */
  @FunctionalInterface
  public interface Source {
    /** 加载一份已解析的不可变主题。 */
    UiTheme load();
  }

  /** Bourse Graphite 的完整 ARGB 颜色令牌。 */
  public static final class Colors {
    /**
     * 热力图方向实块使用三档离散亮度，压住饱和度与明度上限，不把方向色铺成荧光红绿或浅粉浅绿。
     *
     * <p>色相始终来自活动主题的 positive/negative（含 LunaLib 交换后的 token），这里只调整到适合
     * 深色交易终端的清晰色阶；三档保持离散，不形成连续渐变。日历软底另走 {@link #directionalSoftFill}，避免共用同一表面。
     */
    private static final float DIRECTION_STRONG_VALUE = 0.60f;

    private static final float DIRECTION_MEDIUM_VALUE = 0.56f;
    private static final float DIRECTION_SOFT_VALUE = 0.52f;
    private static final float DIRECTION_MIN_SATURATION = 0.54f;
    private static final float DIRECTION_MAX_SATURATION = 0.66f;
    private static final float DIRECTION_PRESSED_DARKEN = 0.08f;
    private static final float DIRECTION_SOFT_SURFACE_MIX = 0.85f;
    private static final double MINIMUM_READABLE_CONTRAST = 4.5d;
    // 进度条是有面积的数据面，不再直接复用为小号文字准备的高亮方向色。
    // 深色主题把方向色压暗到与轨道约 4.25:1，既保留 LunaLib 色相，又避免大面积荧光粉绿。
    private static final double DARK_DATA_FILL_CONTRAST = 4.25d;
    private static final double DARK_THEME_LUMINANCE_LIMIT = 0.25d;

    /** 最底层画布颜色。 */
    private final int background;

    /** 主工作区表面颜色。 */
    private final int surface;

    /** 表格交替行表面颜色。 */
    private final int surfaceAlternate;

    /** 导航轨道与摘要带颜色。 */
    private final int rail;

    /** 分割线和边框颜色。 */
    private final int border;

    /** 主文字颜色。 */
    private final int text;

    /** 次要文字、单位和说明颜色。 */
    private final int mutedText;

    /** 键盘焦点与选中强调色。 */
    private final int focus;

    /** 信息、链接和预测状态色。 */
    private final int info;

    /** 正向数值语义色。 */
    private final int positive;

    /** 负向数值语义色。 */
    private final int negative;

    /** 深色主题中用于方向性进度条/数据面的克制实色；浅色主题沿用自身已足够深的方向色。 */
    private final int positiveDataFill;

    private final int negativeDataFill;

    // 方向色只取决于正/负色相、三档强度与按压位，构造期一次冻结 12 个实块和各自中性墨色；
    // 热力图和日历绘制只做数组索引，不在每帧执行 HSV 转换或多次 WCAG 幂运算。
    private final int[] directionalFills;
    private final int[] directionalInks;
    private final int[] directionalSoftFills;

    /** 警告和实验状态色。 */
    private final int warning;

    /** 阻断错误、强平和欠款色。 */
    private final int critical;

    /** 已确认成功状态色。 */
    private final int success;

    /** K 线图表的强调/事件色。 */
    private final int warm;

    /** 五日、十日与二十日均线的图表系列色。 */
    private final int ma5;

    private final int ma10;
    private final int ma20;

    /** 蓝色主操作按钮填充；和用于文字/焦点的强调色分开。 */
    private final int primaryAction;

    /** 多分类图表使用的辅助色；始终随当前深浅主题重建。 */
    private final int categorySecondary;

    private final int categoryTertiary;

    /**
     * 独立装饰色阶，只给已批准的结构切面和局部色场使用。
     *
     * <p>这些 token 与 positive/negative/warning/critical 等语义色隔离；卡片装饰不能从指标
     * 语义色临时混色，否则同一位置会随业务涨跌改变含义，也会在浅色白底上混成脏灰。
     */
    private final int decorAccentSoft;

    private final int decorAccent;
    private final int decorAccentStrong;
    private final int decorOnAccent;

    public Colors(
        int background,
        int surface,
        int surfaceAlternate,
        int rail,
        int border,
        int text,
        int mutedText,
        int focus,
        int info,
        int positive,
        int negative,
        int warning,
        int critical,
        int success,
        int warm,
        int ma5,
        int ma10,
        int ma20) {
      this(
          background,
          surface,
          surfaceAlternate,
          rail,
          border,
          text,
          mutedText,
          focus,
          info,
          positive,
          negative,
          warning,
          critical,
          success,
          warm,
          ma5,
          ma10,
          ma20,
          focus,
          focus,
          info);
    }

    /** 创建带独立蓝色主操作填充的完整色板；旧构造器回退到焦点色保持调用兼容。 */
    public Colors(
        int background,
        int surface,
        int surfaceAlternate,
        int rail,
        int border,
        int text,
        int mutedText,
        int focus,
        int info,
        int positive,
        int negative,
        int warning,
        int critical,
        int success,
        int warm,
        int ma5,
        int ma10,
        int ma20,
        int primaryAction) {
      this(
          background,
          surface,
          surfaceAlternate,
          rail,
          border,
          text,
          mutedText,
          focus,
          info,
          positive,
          negative,
          warning,
          critical,
          success,
          warm,
          ma5,
          ma10,
          ma20,
          primaryAction,
          focus,
          info);
    }

    /** 创建包含资产构成等图表辅助分类色的完整色板。 */
    public Colors(
        int background,
        int surface,
        int surfaceAlternate,
        int rail,
        int border,
        int text,
        int mutedText,
        int focus,
        int info,
        int positive,
        int negative,
        int warning,
        int critical,
        int success,
        int warm,
        int ma5,
        int ma10,
        int ma20,
        int primaryAction,
        int categorySecondary,
        int categoryTertiary) {
      // 旧构造器服务只验证布局或文本的测试夹具；没有显式装饰 token 时退回中性层，
      // 不能偷用主操作色或语义色冒充装饰，正式主题必须走下面的完整构造器。
      this(
          background,
          surface,
          surfaceAlternate,
          rail,
          border,
          text,
          mutedText,
          focus,
          info,
          positive,
          negative,
          warning,
          critical,
          success,
          warm,
          ma5,
          ma10,
          ma20,
          primaryAction,
          categorySecondary,
          categoryTertiary,
          surfaceAlternate,
          rail,
          border,
          TradingWorkstationPaletteV1.ensureContrast(text, border, MINIMUM_READABLE_CONTRAST));
    }

    /** 创建包含独立装饰色阶的完整主题色板；浅深主题必须各自提供已冻结的装饰 token。 */
    public Colors(
        int background,
        int surface,
        int surfaceAlternate,
        int rail,
        int border,
        int text,
        int mutedText,
        int focus,
        int info,
        int positive,
        int negative,
        int warning,
        int critical,
        int success,
        int warm,
        int ma5,
        int ma10,
        int ma20,
        int primaryAction,
        int categorySecondary,
        int categoryTertiary,
        int decorAccentSoft,
        int decorAccent,
        int decorAccentStrong,
        int decorOnAccent) {
      this.background = background;
      this.surface = surface;
      this.surfaceAlternate = surfaceAlternate;
      this.rail = rail;
      this.border = border;
      this.text = text;
      this.mutedText = mutedText;
      this.focus = focus;
      this.info = info;
      this.positive = positive;
      this.negative = negative;
      this.positiveDataFill = restrainedDataFill(positive, rail, background);
      this.negativeDataFill = restrainedDataFill(negative, rail, background);
      this.warning = warning;
      this.critical = critical;
      this.success = success;
      this.warm = warm;
      this.ma5 = ma5;
      this.ma10 = ma10;
      this.ma20 = ma20;
      this.primaryAction = primaryAction;
      this.categorySecondary = categorySecondary;
      this.categoryTertiary = categoryTertiary;
      this.decorAccentSoft = decorAccentSoft;
      this.decorAccent = decorAccent;
      this.decorAccentStrong = decorAccentStrong;
      this.decorOnAccent = decorOnAccent;
      int[] fills = new int[12];
      int[] inks = new int[12];
      int[] bases = {positive, negative};
      float[] levels = {DIRECTION_SOFT_VALUE, DIRECTION_MEDIUM_VALUE, DIRECTION_STRONG_VALUE};
      for (int toneIndex = 0; toneIndex < 2; toneIndex++) {
        for (int levelIndex = 0; levelIndex < 3; levelIndex++) {
          float unpressedValue = levels[levelIndex];
          for (int pressedIndex = 0; pressedIndex < 2; pressedIndex++) {
            float value =
                pressedIndex == 1
                    ? Math.max(0f, unpressedValue - DIRECTION_PRESSED_DARKEN)
                    : unpressedValue;
            int fill = vividDirectionalFill(bases[toneIndex], value);
            int index = ((toneIndex * 3 + levelIndex) * 2) + pressedIndex;
            fills[index] = fill;
            inks[index] = computeDirectionalInk(fill);
          }
        }
      }
      directionalFills = fills;
      directionalInks = inks;
      directionalSoftFills =
          new int[] {
            mixRgb(positive, surface, DIRECTION_SOFT_SURFACE_MIX),
            mixRgb(negative, surface, DIRECTION_SOFT_SURFACE_MIX)
          };
    }

    public int background() {
      return background;
    }

    /** 当前活动主题是否属于深色面板；供控件选择同色系的深色实体表面，而不是读取模式枚举。 */
    public boolean isDarkMode() {
      return relativeLuminance(background) < DARK_THEME_LUMINANCE_LIMIT;
    }

    public int surface() {
      return surface;
    }

    public int surfaceAlternate() {
      return surfaceAlternate;
    }

    public int rail() {
      return rail;
    }

    public int border() {
      return border;
    }

    public int text() {
      return text;
    }

    public int mutedText() {
      return mutedText;
    }

    public int focus() {
      return focus;
    }

    /** 返回独立于面板底色的蓝色主操作按钮填充。 */
    public int primaryAction() {
      return primaryAction;
    }

    public int categorySecondary() {
      return categorySecondary;
    }

    public int categoryTertiary() {
      return categoryTertiary;
    }

    /** 装饰色阶的浅承接面；只允许结构装饰使用，不承载数据或状态。 */
    public int decorAccentSoft() {
      return decorAccentSoft;
    }

    /** 装饰色阶的主色面。 */
    public int decorAccent() {
      return decorAccent;
    }

    /** 装饰色阶的深一档强调面。 */
    public int decorAccentStrong() {
      return decorAccentStrong;
    }

    /** 装饰强调面若需要文字时的可读墨色；默认为深色主题浅墨、浅色主题深墨。 */
    public int decorOnAccent() {
      return decorOnAccent;
    }

    /** 为任意实心背景选择黑字或白字，供选中按钮、页签和徽标统一使用。 */
    public int inkFor(int backgroundArgb) {
      return TradingWorkstationPaletteV1.chooseInk(backgroundArgb);
    }

    /** 把前景色向可读黑白端点调整，直到在指定背景上达到最低对比度。 */
    public int ensureContrast(int foregroundArgb, int backgroundArgb, double minimum) {
      return TradingWorkstationPaletteV1.ensureContrast(foregroundArgb, backgroundArgb, minimum);
    }

    public int accent() {
      return focus;
    }

    public int info() {
      return info;
    }

    public int positive() {
      return positive;
    }

    public int negative() {
      return negative;
    }

    /**
     * 返回方向性进度条与数据面使用的实色，不把文字语义色直接铺成大块高亮填充。
     *
     * <p>色相始终来自当前主题的 positive/negative，因此 LunaLib 交换涨跌色后会自动跟随；
     * 浅色主题保留已经足够深的原色，深色主题只通过向黑色收敛明度把轨道对比压回约 4.25:1， 在满足非文本对比的同时避免大面积荧光色抢先于正文数值。
     */
    public int directionalDataFill(UiSemanticToneV1 tone) {
      UiSemanticToneV1 directional = Objects.requireNonNull(tone, "tone").requireDirectional();
      return directional == UiSemanticToneV1.POSITIVE ? positiveDataFill : negativeDataFill;
    }

    public int warning() {
      return warning;
    }

    public int critical() {
      return critical;
    }

    public int success() {
      return success;
    }

    public int warm() {
      return warm;
    }

    public int ma5() {
      return ma5;
    }

    public int ma10() {
      return ma10;
    }

    public int ma20() {
      return ma20;
    }

    /**
     * 返回热力图使用的高饱和方向实块；强度只落入低/中/高三档。
     *
     * <p>色相完全继承活动主题的 positive/negative，因此 LunaLib 交换方向或替换主题 token 后仍
     * 自动跟随。这里把明度和饱和度从文字色提升到行情图块区间，不读取 RGB 猜测红绿含义。
     */
    public int directionalFill(UiSemanticToneV1 tone, float intensity, boolean pressed) {
      UiSemanticToneV1 directional = Objects.requireNonNull(tone, "tone").requireDirectional();
      if (!Float.isFinite(intensity) || intensity < 0f || intensity > 1f) {
        throw new IllegalArgumentException("direction intensity must be finite and in [0, 1]");
      }
      int levelIndex;
      if (intensity >= 0.66f) {
        levelIndex = 2;
      } else if (intensity >= 0.33f) {
        levelIndex = 1;
      } else {
        levelIndex = 0;
      }
      int toneIndex = directional == UiSemanticToneV1.POSITIVE ? 0 : 1;
      return directionalFills[((toneIndex * 3 + levelIndex) * 2) + (pressed ? 1 : 0)];
    }

    /**
     * 返回日历等低饱和信息块使用的方向软底。
     *
     * <p>软底由活动方向色向当前主题主表面混合，深色模式不会错误混成接近白色的色块；热力图仍 使用独立高饱和档位，两者共享方向 token 但不共享表面明度。
     */
    public int directionalSoftFill(UiSemanticToneV1 tone) {
      UiSemanticToneV1 directional = Objects.requireNonNull(tone, "tone").requireDirectional();
      return directionalSoftFills[directional == UiSemanticToneV1.POSITIVE ? 0 : 1];
    }

    /** 在指定背景上为任意首选文字色计算最低 4.5:1 的可读色。 */
    public int readableText(int preferredArgb, int backgroundArgb) {
      return ensureContrast(preferredArgb, backgroundArgb, MINIMUM_READABLE_CONTRAST);
    }

    /**
     * 保留当前方向语义，在指定背景上计算可读的涨跌文字色。
     *
     * <p>与 {@link #directionalInk(int)} 不同，本方法不把文字退化成黑白，而是继续使用活动主题的 positive/negative 色相；LunaLib
     * 交换涨跌配色后，同一语义文本会自动换到另一侧 token。
     */
    public int directionalText(UiSemanticToneV1 tone, int backgroundArgb) {
      UiSemanticToneV1 directional = Objects.requireNonNull(tone, "tone").requireDirectional();
      int preferred = directional == UiSemanticToneV1.POSITIVE ? positive : negative;
      return readableText(preferred, backgroundArgb);
    }

    /**
     * 为已经计算出的方向实块选择对比度最高的中性前景。
     *
     * <p>先使用当前主题的正文色和画布色；若主题自身对比度不足，再退回纯黑/纯白，避免自定义色值 让文字融入色块。该选择只依赖填充明度，绝不重新判断涨跌方向。
     */
    public int directionalInk(int fillArgb) {
      for (int index = 0; index < directionalFills.length; index++) {
        if (directionalFills[index] == fillArgb) {
          return directionalInks[index];
        }
      }
      return computeDirectionalInk(fillArgb);
    }

    private int computeDirectionalInk(int fillArgb) {
      int themed = betterContrast(fillArgb, text, background);
      if (contrastRatio(fillArgb, themed) >= MINIMUM_READABLE_CONTRAST) {
        return themed;
      }
      return betterContrast(fillArgb, 0xffffffff, 0xff000000);
    }

    private static int betterContrast(int background, int first, int second) {
      return contrastRatio(background, first) >= contrastRatio(background, second) ? first : second;
    }

    /**
     * 为深色主题的数据面计算克制实色。
     *
     * <p>方向文字色在深色背景上通常具有 7:1 到 10:1 的对比，放在细字上清晰，但直接铺成 8px-10px 高的进度条会形成刺眼粉绿块。这里保持 RGB
     * 比例不变、只向黑色缩放，二分查找 与轨道对比最接近目标且不低于目标的最大亮度；不改变浅色主题，也不触碰热力图专用高饱和色阶。
     */
    private static int restrainedDataFill(int baseArgb, int railArgb, int backgroundArgb) {
      if (relativeLuminance(backgroundArgb) >= DARK_THEME_LUMINANCE_LIMIT
          || contrastRatio(baseArgb, railArgb) <= DARK_DATA_FILL_CONTRAST) {
        return baseArgb;
      }
      float low = 0f;
      float high = 1f;
      int best = baseArgb;
      // 十二次足够把 8 位颜色收敛到 1/4096 通道步长附近，且只在主题构造时执行一次。
      for (int iteration = 0; iteration < 12; iteration++) {
        float amount = (low + high) * 0.5f;
        int candidate = mixRgb(baseArgb, 0xff000000, amount);
        if (contrastRatio(candidate, railArgb) >= DARK_DATA_FILL_CONTRAST) {
          best = candidate;
          low = amount;
        } else {
          high = amount;
        }
      }
      return 0xff000000 | (best & 0x00ffffff);
    }

    private static double contrastRatio(int first, int second) {
      double light = relativeLuminance(first);
      double dark = relativeLuminance(second);
      if (light < dark) {
        double swap = light;
        light = dark;
        dark = swap;
      }
      return (light + 0.05d) / (dark + 0.05d);
    }

    private static double relativeLuminance(int argb) {
      double red = linearChannel((argb >>> 16) & 0xff);
      double green = linearChannel((argb >>> 8) & 0xff);
      double blue = linearChannel(argb & 0xff);
      return 0.2126d * red + 0.7152d * green + 0.0722d * blue;
    }

    private static double linearChannel(int channel) {
      double normalized = channel / 255d;
      return normalized <= 0.03928d
          ? normalized / 12.92d
          : Math.pow((normalized + 0.055d) / 1.055d, 2.4d);
    }

    private static int mixRgb(int first, int second, float ratio) {
      float clamped = Math.max(0f, Math.min(1f, ratio));
      int red =
          Math.round(((first >>> 16) & 0xff) * (1f - clamped) + ((second >>> 16) & 0xff) * clamped);
      int green =
          Math.round(((first >>> 8) & 0xff) * (1f - clamped) + ((second >>> 8) & 0xff) * clamped);
      int blue = Math.round((first & 0xff) * (1f - clamped) + (second & 0xff) * clamped);
      return 0xff000000 | (red << 16) | (green << 8) | blue;
    }

    /**
     * 保持主题色相不变，把方向文字色转换为热力图实块色。
     *
     * <p>RGB 先转到 HSV，只调整饱和度和明度，因此自定义蓝色/橙色主题仍保持蓝色/橙色，而不会 被固定红绿常量覆盖。结果由离散档位决定，不在同一档内插值。
     */
    private static int vividDirectionalFill(int baseArgb, float targetValue) {
      float red = ((baseArgb >>> 16) & 0xff) / 255f;
      float green = ((baseArgb >>> 8) & 0xff) / 255f;
      float blue = (baseArgb & 0xff) / 255f;
      float maximum = Math.max(red, Math.max(green, blue));
      float minimum = Math.min(red, Math.min(green, blue));
      float delta = maximum - minimum;
      float hue;
      if (delta <= 0.00001f) {
        hue = 0f;
      } else if (red >= green && red >= blue) {
        hue = ((green - blue) / delta) % 6f;
      } else if (green >= blue) {
        hue = (blue - red) / delta + 2f;
      } else {
        hue = (red - green) / delta + 4f;
      }
      hue = (hue / 6f + 1f) % 1f;
      float saturation = maximum <= 0.00001f ? 0f : Math.min(1f, delta / maximum);
      saturation =
          Math.max(DIRECTION_MIN_SATURATION, Math.min(DIRECTION_MAX_SATURATION, saturation));
      float value = Math.max(0f, Math.min(1f, targetValue));
      float sector = hue * 6f;
      int region = (int) Math.floor(sector) % 6;
      float fraction = sector - (float) Math.floor(sector);
      float p = value * (1f - saturation);
      float q = value * (1f - saturation * fraction);
      float t = value * (1f - saturation * (1f - fraction));
      float outRed;
      float outGreen;
      float outBlue;
      switch (region) {
        case 0:
          outRed = value;
          outGreen = t;
          outBlue = p;
          break;
        case 1:
          outRed = q;
          outGreen = value;
          outBlue = p;
          break;
        case 2:
          outRed = p;
          outGreen = value;
          outBlue = t;
          break;
        case 3:
          outRed = p;
          outGreen = q;
          outBlue = value;
          break;
        case 4:
          outRed = t;
          outGreen = p;
          outBlue = value;
          break;
        default:
          outRed = value;
          outGreen = p;
          outBlue = q;
          break;
      }
      int redByte = Math.max(0, Math.min(255, Math.round(outRed * 255f)));
      int greenByte = Math.max(0, Math.min(255, Math.round(outGreen * 255f)));
      int blueByte = Math.max(0, Math.min(255, Math.round(outBlue * 255f)));
      return 0xff000000 | (redByte << 16) | (greenByte << 8) | blueByte;
    }
  }

  /** 明确的文字层级与行高令牌。 */
  public static final class Typography {
    /** 宿主可用的字体族键。 */
    private final String fontFamily;

    /** 终端标题字号。 */
    private final int titleSize;

    /** 终端标题行高。 */
    private final int titleLineHeight;

    /** 区域标题字号。 */
    private final int sectionSize;

    /** 区域标题行高。 */
    private final int sectionLineHeight;

    /** 正文字号。 */
    private final int bodySize;

    /** 正文行高。 */
    private final int bodyLineHeight;

    /** 表格字号。 */
    private final int tableSize;

    /** 表格行高。 */
    private final int tableLineHeight;

    /** 重点数字字号。 */
    private final int numericSize;

    /** 重点数字行高。 */
    private final int numericLineHeight;

    /** 微标签字号。 */
    private final int microSize;

    /** 微标签行高。 */
    private final int microLineHeight;

    /** 宿主字体是否提供稳定数字宽度。 */
    private final boolean tabularNumbers;

    public Typography(
        String fontFamily,
        int titleSize,
        int titleLineHeight,
        int sectionSize,
        int sectionLineHeight,
        int bodySize,
        int bodyLineHeight,
        int tableSize,
        int tableLineHeight,
        int numericSize,
        int numericLineHeight,
        int microSize,
        int microLineHeight,
        boolean tabularNumbers) {
      this.fontFamily = requireText(fontFamily, "fontFamily");
      this.titleSize = typeSize(titleSize, "titleSize");
      this.titleLineHeight = checkedLineHeight(titleLineHeight, titleSize, "titleLineHeight");
      this.sectionSize = typeSize(sectionSize, "sectionSize");
      this.sectionLineHeight =
          checkedLineHeight(sectionLineHeight, sectionSize, "sectionLineHeight");
      this.bodySize = typeSize(bodySize, "bodySize");
      this.bodyLineHeight = checkedLineHeight(bodyLineHeight, bodySize, "bodyLineHeight");
      this.tableSize = typeSize(tableSize, "tableSize");
      this.tableLineHeight = checkedLineHeight(tableLineHeight, tableSize, "tableLineHeight");
      this.numericSize = typeSize(numericSize, "numericSize");
      this.numericLineHeight =
          checkedLineHeight(numericLineHeight, numericSize, "numericLineHeight");
      this.microSize = typeSize(microSize, "microSize");
      this.microLineHeight = checkedLineHeight(microLineHeight, microSize, "microLineHeight");
      this.tabularNumbers = tabularNumbers;
    }

    public String fontFamily() {
      return fontFamily;
    }

    public int titleSize() {
      return titleSize;
    }

    public int titleLineHeight() {
      return titleLineHeight;
    }

    public int sectionSize() {
      return sectionSize;
    }

    public int sectionLineHeight() {
      return sectionLineHeight;
    }

    public int bodySize() {
      return bodySize;
    }

    public int bodyLineHeight() {
      return bodyLineHeight;
    }

    public int headingSize() {
      return sectionSize;
    }

    public int lineHeight() {
      return bodyLineHeight;
    }

    public int tableSize() {
      return tableSize;
    }

    public int tableLineHeight() {
      return tableLineHeight;
    }

    public int numericSize() {
      return numericSize;
    }

    public int numericLineHeight() {
      return numericLineHeight;
    }

    public int microSize() {
      return microSize;
    }

    public int microLineHeight() {
      return microLineHeight;
    }

    public boolean tabularNumbers() {
      return tabularNumbers;
    }
  }

  /** 间距与固定控件尺寸令牌。 */
  public static final class Metrics {
    /** 基础间距单位。 */
    private final int unit;

    /** 常用组件间隔。 */
    private final int gap;

    /** 常用容器内边距。 */
    private final int padding;

    /** 标准表格行高。 */
    private final int rowHeight;

    /** 标准按钮高度。 */
    private final int buttonHeight;

    /** 表头固定高度。 */
    private final int tableHeaderHeight;

    /** 全局命令栏高度。 */
    private final int commandBarHeight;

    /** 底部状态栏高度。 */
    private final int statusBarHeight;

    /** 最小指针命中目标。 */
    private final int minimumHitTarget;

    public Metrics(
        int unit,
        int gap,
        int padding,
        int rowHeight,
        int buttonHeight,
        int tableHeaderHeight,
        int commandBarHeight,
        int statusBarHeight,
        int minimumHitTarget) {
      this.unit = positive(unit, "unit");
      this.gap = nonNegative(gap, "gap");
      this.padding = nonNegative(padding, "padding");
      this.rowHeight = positive(rowHeight, "rowHeight");
      this.buttonHeight = positive(buttonHeight, "buttonHeight");
      this.tableHeaderHeight = positive(tableHeaderHeight, "tableHeaderHeight");
      this.commandBarHeight = positive(commandBarHeight, "commandBarHeight");
      this.statusBarHeight = positive(statusBarHeight, "statusBarHeight");
      this.minimumHitTarget = positive(minimumHitTarget, "minimumHitTarget");
    }

    public int unit() {
      return unit;
    }

    public int gap() {
      return gap;
    }

    public int padding() {
      return padding;
    }

    public int rowHeight() {
      return rowHeight;
    }

    public int buttonHeight() {
      return buttonHeight;
    }

    public int tableHeaderHeight() {
      return tableHeaderHeight;
    }

    public int commandBarHeight() {
      return commandBarHeight;
    }

    public int statusBarHeight() {
      return statusBarHeight;
    }

    public int minimumHitTarget() {
      return minimumHitTarget;
    }
  }

  /** 边框、焦点线和圆角令牌。 */
  public static final class Borders {
    private final int dividerWidth;
    private final int focusWidth;
    private final int panelRadius;
    private final int controlRadius;
    private final int modalRadius;

    public Borders(
        int dividerWidth, int focusWidth, int panelRadius, int controlRadius, int modalRadius) {
      this.dividerWidth = nonNegative(dividerWidth, "dividerWidth");
      this.focusWidth = nonNegative(focusWidth, "focusWidth");
      this.panelRadius = nonNegative(panelRadius, "panelRadius");
      this.controlRadius = nonNegative(controlRadius, "controlRadius");
      this.modalRadius = nonNegative(modalRadius, "modalRadius");
    }

    public int dividerWidth() {
      return dividerWidth;
    }

    public int width() {
      return dividerWidth;
    }

    public int focusWidth() {
      return focusWidth;
    }

    public int panelRadius() {
      return panelRadius;
    }

    public int controlRadius() {
      return controlRadius;
    }

    public int radius() {
      return controlRadius;
    }

    public int modalRadius() {
      return modalRadius;
    }
  }

  /** 与区域设置无关的精度和分组规则。 */
  public static final class NumberFormats {
    private final int moneyDecimals;
    private final int priceDecimals;
    private final int quantityDecimals;
    private final int percentDecimals;
    private final boolean grouping;

    public NumberFormats(
        int moneyDecimals,
        int priceDecimals,
        int quantityDecimals,
        int percentDecimals,
        boolean grouping) {
      this.moneyDecimals = nonNegative(moneyDecimals, "moneyDecimals");
      this.priceDecimals = nonNegative(priceDecimals, "priceDecimals");
      this.quantityDecimals = nonNegative(quantityDecimals, "quantityDecimals");
      this.percentDecimals = nonNegative(percentDecimals, "percentDecimals");
      this.grouping = grouping;
    }

    public int moneyDecimals() {
      return moneyDecimals;
    }

    public int priceDecimals() {
      return priceDecimals;
    }

    public int quantityDecimals() {
      return quantityDecimals;
    }

    public int percentDecimals() {
      return percentDecimals;
    }

    public boolean grouping() {
      return grouping;
    }
  }

  private final String id;
  private final int schemaVersion;
  private final Colors colors;
  private final Typography typography;
  private final Metrics metrics;
  private final Borders borders;
  private final NumberFormats numberFormats;

  private static volatile PriceDirectionColorConvention activeDirectionConvention =
      PriceDirectionColorConvention.INTERNATIONAL;
  private static volatile String activeLocale = "";

  /** 活动主题在切换深浅模式或方向色约定时整体重建，绘制阶段仍只读不可变快照。 */
  private static volatile UiTheme active = createDefaultsForCurrentPalette();

  /** 创建一份已解析的不可变主题；标识为空或版本非正时拒绝构造。 */
  public UiTheme(
      String id,
      int schemaVersion,
      Colors colors,
      Typography typography,
      Metrics metrics,
      Borders borders,
      NumberFormats numberFormats) {
    this.id = requireText(id, "id");
    if (schemaVersion <= 0) {
      throw new IllegalArgumentException("schemaVersion must be positive");
    }
    this.schemaVersion = schemaVersion;
    this.colors = Objects.requireNonNull(colors, "colors");
    this.typography = Objects.requireNonNull(typography, "typography");
    this.metrics = Objects.requireNonNull(metrics, "metrics");
    this.borders = Objects.requireNonNull(borders, "borders");
    this.numberFormats = Objects.requireNonNull(numberFormats, "numberFormats");
  }

  /** 返回冻结的 Bourse Graphite 默认主题。 */
  public static UiTheme defaults() {
    return active;
  }

  /** 返回指定涨跌配色约定对应的不可变主题；AUTO 跟随已解析 UI 区域。 */
  public static UiTheme forDirectionConvention(
      PriceDirectionColorConvention convention, String locale) {
    UiTheme base = createDefaultsForCurrentPalette();
    return isChineseDirection(convention, locale) ? createChineseDirectionTheme(base) : base;
  }

  /** 在终端/预览构建组件前激活本会话唯一的活动主题；仅影响后续读取，不回写任何业务状态。 */
  public static synchronized void activateDirectionConvention(
      PriceDirectionColorConvention convention, String locale) {
    activeDirectionConvention = Objects.requireNonNull(convention, "convention");
    activeLocale = locale == null ? "" : locale;
    active = createDefaultsForCurrentPalette();
    if (isChineseDirection(activeDirectionConvention, activeLocale)) {
      active = createChineseDirectionTheme(active);
    }
  }

  /**
   * 切换黑白外观并立即用当前方向色约定重建活动主题。
   *
   * <p>调用方在构建 retained 树前执行；该入口只改变主题 token，不读取或写入业务状态。
   */
  public static synchronized void activateThemeMode(TerminalThemeModeV1 mode) {
    TradingWorkstationPaletteV1.activateMode(Objects.requireNonNull(mode, "mode"));
    active = createDefaultsForCurrentPalette();
    if (isChineseDirection(activeDirectionConvention, activeLocale)) {
      active = createChineseDirectionTheme(active);
    }
  }

  /** 恢复默认深色与国际方向色；供独立测试和确定性离线工具恢复进程状态。 */
  public static synchronized void resetActiveDirectionConvention() {
    TradingWorkstationPaletteV1.activateMode(TradingWorkstationPaletteV1.DEFAULT_MODE);
    activeDirectionConvention = PriceDirectionColorConvention.INTERNATIONAL;
    activeLocale = "";
    active = createDefaultsForCurrentPalette();
  }

  private static UiTheme createDefaultsForCurrentPalette() {
    return new UiTheme(
        BOURSE_GRAPHITE,
        DEFAULT_SCHEMA_VERSION,
        new Colors(
            TradingWorkstationPaletteV1.BACKGROUND,
            TradingWorkstationPaletteV1.PANEL,
            TradingWorkstationPaletteV1.PANEL_ALTERNATE,
            TradingWorkstationPaletteV1.NAV,
            TradingWorkstationPaletteV1.EDGE,
            TradingWorkstationPaletteV1.TEXT,
            TradingWorkstationPaletteV1.MUTED_TEXT,
            TradingWorkstationPaletteV1.ACCENT,
            TradingWorkstationPaletteV1.INFO,
            TradingWorkstationPaletteV1.POSITIVE,
            TradingWorkstationPaletteV1.NEGATIVE,
            TradingWorkstationPaletteV1.WARNING,
            TradingWorkstationPaletteV1.NEGATIVE,
            TradingWorkstationPaletteV1.POSITIVE,
            TradingWorkstationPaletteV1.CHART_WARM,
            TradingWorkstationPaletteV1.CHART_MA5,
            TradingWorkstationPaletteV1.CHART_MA10,
            TradingWorkstationPaletteV1.CHART_MA20,
            TradingWorkstationPaletteV1.ACTION_PRIMARY,
            TradingWorkstationPaletteV1.CATEGORY_SECONDARY,
            TradingWorkstationPaletteV1.CATEGORY_TERTIARY,
            TradingWorkstationPaletteV1.DECOR_ACCENT_SOFT,
            TradingWorkstationPaletteV1.DECOR_ACCENT,
            TradingWorkstationPaletteV1.DECOR_ACCENT_STRONG,
            TradingWorkstationPaletteV1.DECOR_ON_ACCENT),
        new Typography("default", 22, 26, 16, 20, 15, 19, 15, 19, 16, 20, 12, 15, true),
        new Metrics(4, 8, 12, 24, 28, 32, 48, 24, 24),
        // 深浅两套模式共用同一几何 token，布局与命中不会随配色切换。
        new Borders(1, 2, 18, 12, 22),
        new NumberFormats(4, 4, 0, 2, true));
  }

  private static UiTheme createChineseDirectionTheme(UiTheme base) {
    UiTheme.Colors colors = base.colors();
    UiTheme.Colors chinese =
        new Colors(
            colors.background(),
            colors.surface(),
            colors.surfaceAlternate(),
            colors.rail(),
            colors.border(),
            colors.text(),
            colors.mutedText(),
            colors.focus(),
            colors.info(),
            colors.negative(),
            colors.positive(),
            colors.warning(),
            colors.critical(),
            colors.success(),
            colors.warm(),
            colors.ma5(),
            colors.ma10(),
            colors.ma20(),
            colors.primaryAction(),
            colors.categorySecondary(),
            colors.categoryTertiary(),
            colors.decorAccentSoft(),
            colors.decorAccent(),
            colors.decorAccentStrong(),
            colors.decorOnAccent());
    return new UiTheme(
        base.id(),
        base.schemaVersion(),
        chinese,
        base.typography(),
        base.metrics(),
        base.borders(),
        base.numberFormats());
  }

  private static boolean isChineseDirection(
      PriceDirectionColorConvention convention, String locale) {
    if (convention == PriceDirectionColorConvention.CHINESE) {
      return true;
    }
    if (convention != PriceDirectionColorConvention.AUTO || locale == null) {
      return false;
    }
    return locale.trim().toLowerCase(java.util.Locale.ROOT).startsWith("zh");
  }

  /** 通过宿主提供的来源加载已解析主题；绘制阶段不得再次解析配置。 */
  public static UiTheme load(Source source) {
    return Objects.requireNonNull(
        Objects.requireNonNull(source, "source").load(), "theme source returned null");
  }

  public String id() {
    return id;
  }

  public int schemaVersion() {
    return schemaVersion;
  }

  public Colors colors() {
    return colors;
  }

  public Typography typography() {
    return typography;
  }

  public Metrics metrics() {
    return metrics;
  }

  public Borders borders() {
    return borders;
  }

  public NumberFormats numberFormats() {
    return numberFormats;
  }

  private static String requireText(String value, String label) {
    if (value == null || value.isEmpty()) {
      throw new IllegalArgumentException(label + " must be non-empty");
    }
    return value;
  }

  private static int positive(int value, String label) {
    if (value <= 0) {
      throw new IllegalArgumentException(label + " must be positive");
    }
    return value;
  }

  private static int nonNegative(int value, String label) {
    if (value < 0) {
      throw new IllegalArgumentException(label + " must be non-negative");
    }
    return value;
  }

  private static int typeSize(int value, String label) {
    return positive(value, label);
  }

  private static int checkedLineHeight(int value, int size, String label) {
    int checked = positive(value, label);
    if (checked < size) {
      throw new IllegalArgumentException(label + " must not be smaller than text size");
    }
    return checked;
  }
}
