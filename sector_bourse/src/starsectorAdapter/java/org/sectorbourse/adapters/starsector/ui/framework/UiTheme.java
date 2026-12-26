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

    /** 警告和实验状态色。 */
    private final int warning;

    /** 阻断错误、强平和欠款色。 */
    private final int critical;

    /** 已确认成功状态色。 */
    private final int success;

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
        int success) {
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
      this.warning = warning;
      this.critical = critical;
      this.success = success;
    }

    public int background() {
      return background;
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

    public int warning() {
      return warning;
    }

    public int critical() {
      return critical;
    }

    public int success() {
      return success;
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

  private static final UiTheme DEFAULT = createDefaults();
  private static final UiTheme CHINESE_DIRECTION = createChineseDirectionTheme(DEFAULT);

  /** 纯绘制方向色例外；生命周期仍由 Campaign 会话安装和关闭显式复位。 */
  private static volatile UiTheme active = DEFAULT;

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
    return isChineseDirection(convention, locale) ? CHINESE_DIRECTION : DEFAULT;
  }

  /** 在终端/预览构建组件前激活本会话唯一的活动主题；仅影响后续读取，不回写任何业务状态。 */
  public static void activateDirectionConvention(
      PriceDirectionColorConvention convention, String locale) {
    active = forDirectionConvention(convention, locale);
  }

  /** 恢复默认国际方向色；供独立测试和确定性离线工具恢复进程状态。 */
  public static void resetActiveDirectionConvention() {
    active = DEFAULT;
  }

  private static UiTheme createDefaults() {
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
            TradingWorkstationPaletteV1.POSITIVE),
        new Typography("default", 22, 26, 16, 20, 15, 19, 15, 19, 16, 20, 12, 15, true),
        new Metrics(4, 8, 12, 24, 28, 32, 48, 24, 24),
        new Borders(1, 2, 16, 8, 20),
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
            colors.success());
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
