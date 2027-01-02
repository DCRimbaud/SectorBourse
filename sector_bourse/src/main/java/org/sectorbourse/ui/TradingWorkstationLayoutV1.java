/*
 * 职责：把逻辑视口解析为原生交易工作台的稳定、不重叠区域。
 * 输入/输出：按 1920x1080 母版比例输出 header、内嵌导航槽及左右/中央区域边界。
 * 不变量：主区域不重叠；导航槽位于 header 内；所有分辨率保持同一结构，不切换紧凑布局。
 * 失败语义：非有限尺寸或低于支持视口时拒绝解析。
 * 最近修改：2027-01-02。
 */
package org.sectorbourse.ui;

import java.util.Optional;

/** 原生交易工作台的不可变响应式几何。 */
public final class TradingWorkstationLayoutV1 {
  public static final float MIN_WIDTH = 1170f;
  public static final float MIN_HEIGHT = 700f;
  public static final float BASE_WIDTH = 1920f;
  public static final float BASE_HEIGHT = 1080f;
  public static final float GUTTER = 8f;

  /** 1920×1080 母版统一缩放到屏幕内约 92%，四边保留可见 Campaign 地图。 */
  public static final float WINDOW_FIT_RATIO = 0.92f;

  /** 唯一单行命令栏高度；不再按分辨率切换紧凑/标准结构。 */
  // 顶栏承载行业行情、两行时钟和两行资金指标。卡片使用实体装甲后，外沿与倒角会向内占用
  // 约 4–6px；64px 给内部内容保留完整安全区，同时不挤占下方主图的既有高度预算。
  public static final float HEADER_HEIGHT = 64f;

  /** 1920 母版中的左轨 300px、右轨 400px；其他尺寸沿用同一比例。 */
  public static final float MARKET_WIDTH_RATIO = 300f / BASE_WIDTH;

  public static final float TICKET_WIDTH_RATIO = 400f / BASE_WIDTH;
  public static final float INFO_STRIP_HEIGHT = 52f;
  public static final float DETAILED_INFO_STRIP_HEIGHT = 56f;

  /** 顶部全局命令栏。 */
  private final Bounds header;

  /** header 内嵌的导航槽；不再创建独立横向导航面板。 */
  private final Bounds navigation;

  /** 左侧自选/市场表。 */
  private final Bounds marketWatch;

  /** 当前品种报价条。 */
  private final Bounds quote;

  /** 中央价格图表区。 */
  private final Bounds chart;

  /** 右侧订单票据。 */
  private final Bounds ticket;

  /** 工作台外框高度；用于圆角外壳、裁剪与测试，不再为底部托盘预留高度。 */
  private final float windowHeight;

  private TradingWorkstationLayoutV1(
      Bounds header,
      Bounds navigation,
      Bounds marketWatch,
      Bounds quote,
      Bounds chart,
      Bounds ticket,
      float windowHeight) {
    this.header = header;
    this.navigation = navigation;
    this.marketWatch = marketWatch;
    this.quote = quote;
    this.chart = chart;
    this.ticket = ticket;
    this.windowHeight = windowHeight;
  }

  /** 解析以屏幕中心锚定、保持 16:9 的母版工作台外框；小于布局下限时回退到最小可布局尺寸。 */
  public static Bounds centeredWindow(float screenWidth, float screenHeight) {
    if (!Float.isFinite(screenWidth)
        || !Float.isFinite(screenHeight)
        || screenWidth <= 0f
        || screenHeight <= 0f) {
      throw new IllegalArgumentException("screen dimensions must be finite and positive");
    }
    float screenScale = Math.min(screenWidth / BASE_WIDTH, screenHeight / BASE_HEIGHT);
    float scale = screenScale * WINDOW_FIT_RATIO;
    float minimumScale = Math.max(MIN_WIDTH / BASE_WIDTH, MIN_HEIGHT / BASE_HEIGHT);
    if (scale < minimumScale
        && BASE_WIDTH * minimumScale <= screenWidth
        && BASE_HEIGHT * minimumScale <= screenHeight) {
      scale = minimumScale;
    }
    float width = Math.min(screenWidth, Math.max(1f, Math.round(BASE_WIDTH * scale)));
    float height = Math.min(screenHeight, Math.max(1f, Math.round(BASE_HEIGHT * scale)));
    return new Bounds(
        Math.round((screenWidth - width) * 0.5f),
        Math.round((screenHeight - height) * 0.5f),
        width,
        height);
  }

  /** 将真实工作台尺寸换算为 1920×1080 母版的统一缩放系数。 */
  public static float uniformScaleFor(float actualWidth, float actualHeight) {
    if (!Float.isFinite(actualWidth)
        || !Float.isFinite(actualHeight)
        || actualWidth <= 0f
        || actualHeight <= 0f) {
      throw new IllegalArgumentException("workstation dimensions must be finite and positive");
    }
    return Math.min(actualWidth / BASE_WIDTH, actualHeight / BASE_HEIGHT);
  }

  /** 将逻辑视口解析为不重叠的正尺寸工作台区域；低于最小视口时拒绝。 */
  public static TradingWorkstationLayoutV1 resolve(float width, float height) {
    return resolve(width, height, false, false, true, true);
  }

  /**
   * 将逻辑视口解析为工作台区域。
   *
   * @param width 正有限宽度
   * @param height 正有限高度
   * @param legacyExpandedBlotter 兼容旧调用；底部活动托盘已删除，此参数不再影响布局
   * @return 不重叠的响应式布局
   */
  public static TradingWorkstationLayoutV1 resolve(
      float width, float height, boolean legacyExpandedBlotter) {
    return resolve(width, height, false, false);
  }

  /**
   * 将逻辑视口解析为工作台区域；参与归因时只给两行信息条增加 4px 呼吸空间。
   *
   * @param width 正有限宽度
   * @param height 正有限高度
   * @param legacyExpandedBlotter 兼容旧调用；底部活动托盘已删除
   * @param detailedQuote 是否给报价/归因信息条增加 4px，不再恢复旧版独立大报价块
   * @return 不重叠的响应式布局
   */
  public static TradingWorkstationLayoutV1 resolve(
      float width, float height, boolean legacyExpandedBlotter, boolean detailedQuote) {
    return resolve(width, height, false, detailedQuote, true);
  }

  /**
   * 将逻辑视口解析为工作台区域，并允许页面隐藏左栏行情监控。
   *
   * <p>订单、账户、公司和诊断工作区不应为了复用外壳继续占用行情栏宽度。隐藏时市场栏宽度为零， 中央区从左边界开始，右侧票据仍保留明确的独立轨道。
   */
  public static TradingWorkstationLayoutV1 resolve(
      float width,
      float height,
      boolean legacyExpandedBlotter,
      boolean detailedQuote,
      boolean showMarketWatch) {
    return resolve(width, height, false, detailedQuote, showMarketWatch, true);
  }

  /**
   * 将逻辑视口解析为工作台区域，并允许紧凑视口收起右侧检查器。
   *
   * @param showInspector 是否显示右侧票据或上下文检查器；隐藏时中央区回收该轨道
   */
  public static TradingWorkstationLayoutV1 resolve(
      float width,
      float height,
      boolean legacyExpandedBlotter,
      boolean detailedQuote,
      boolean showMarketWatch,
      boolean showInspector) {
    return resolve(
        width, height, legacyExpandedBlotter, detailedQuote, showMarketWatch, showInspector, true);
  }

  /**
   * 将逻辑视口解析为工作台区域，并分别控制右侧检查器和顶部上下文条的占位。
   *
   * <p>行情页不再保留顶部概览条与右侧市场信息栏：关闭 {@code showQuoteStrip} 后， 中央主区直接贴着全局命令栏下沿并回收原本被信息条与纵向 gutter 占据的高度；
   * 其他工作区继续调用六参数重载，保持原有报价条、图表高度和检查器轨道不变。
   *
   * @param showInspector 是否显示右侧票据或上下文检查器
   * @param showQuoteStrip 是否保留顶部上下文条；关闭时主区从 body 顶边开始，quote 返回零高矩形
   */
  public static TradingWorkstationLayoutV1 resolve(
      float width,
      float height,
      boolean legacyExpandedBlotter,
      boolean detailedQuote,
      boolean showMarketWatch,
      boolean showInspector,
      boolean showQuoteStrip) {
    if (!Float.isFinite(width) || !Float.isFinite(height)) {
      throw new IllegalArgumentException("width and height must be finite");
    }
    if (width < MIN_WIDTH || height < MIN_HEIGHT) {
      throw new IllegalArgumentException(
          "workstation viewport is below the supported minimum: " + width + "x" + height);
    }

    float headerHeight = HEADER_HEIGHT;
    TradingWorkstationHeaderLayoutV1 headerSegments =
        TradingWorkstationHeaderLayoutV1.resolve(width, headerHeight);
    float bodyY = headerHeight + GUTTER;
    float bodyHeight = height - bodyY - GUTTER;

    float marketWidth = showMarketWatch ? width * MARKET_WIDTH_RATIO : 0f;
    float ticketWidth = showInspector ? width * TICKET_WIDTH_RATIO : 0f;
    float centerX = showMarketWatch ? marketWidth + GUTTER : 0f;
    float horizontalGutters =
        showMarketWatch && showInspector ? 2f : showMarketWatch || showInspector ? 1f : 0f;
    float centerWidth = width - marketWidth - ticketWidth - GUTTER * horizontalGutters;
    if (centerWidth < 300f) {
      float deficit = 300f - centerWidth;
      if (showMarketWatch) {
        marketWidth = Math.max(220f, marketWidth - deficit * 0.55f);
      }
      if (showInspector) {
        ticketWidth = Math.max(248f, ticketWidth - deficit * 0.45f);
      }
      centerX = showMarketWatch ? marketWidth + GUTTER : 0f;
      horizontalGutters =
          showMarketWatch && showInspector ? 2f : showMarketWatch || showInspector ? 1f : 0f;
      centerWidth = width - marketWidth - ticketWidth - GUTTER * horizontalGutters;
    }
    if (centerWidth <= 0f) {
      throw new IllegalArgumentException("viewport cannot allocate a positive center pane");
    }

    // 报价、中文名称和盘口摘要合并成两行信息条；参与归因只多留 4px。
    // 行情页显式关闭时返回零高 quote，且不保留它与 chart 之间的纵向 gutter，
    // 让热力图/舷窗主区真正吃满释放出来的顶部空间。
    float quoteHeight =
        showQuoteStrip ? (detailedQuote ? DETAILED_INFO_STRIP_HEIGHT : INFO_STRIP_HEIGHT) : 0f;
    float quoteGutter = showQuoteStrip ? GUTTER : 0f;
    float chartY = bodyY + quoteHeight + quoteGutter;
    float chartHeight = bodyHeight - quoteHeight - quoteGutter;
    float ticketX = width - ticketWidth;

    return new TradingWorkstationLayoutV1(
        new Bounds(0f, 0f, width, headerHeight),
        headerSegments.navigation(),
        new Bounds(0f, bodyY, marketWidth, bodyHeight),
        new Bounds(centerX, bodyY, centerWidth, quoteHeight),
        new Bounds(centerX, chartY, centerWidth, chartHeight),
        new Bounds(ticketX, bodyY, ticketWidth, bodyHeight),
        height);
  }

  public Bounds header() {
    return header;
  }

  public Bounds navigation() {
    return navigation;
  }

  public Bounds marketWatch() {
    return marketWatch;
  }

  public Bounds quote() {
    return quote;
  }

  public Bounds chart() {
    return chart;
  }

  public Bounds ticket() {
    return ticket;
  }

  /** 返回工作台完整高度；底部活动托盘已移除，不再存在独立底部区域。 */
  public float windowHeight() {
    return windowHeight;
  }

  /** 逻辑面板坐标系中的不可变左上矩形。 */
  public static final class Bounds {
    private final float x;
    private final float y;
    private final float width;
    private final float height;

    private Bounds(float x, float y, float width, float height) {
      this.x = x;
      this.y = y;
      this.width = width;
      this.height = height;
    }

    /** 创建不参与主网格计算的覆盖层边界，用于紧凑检查器抽屉。 */
    public static Bounds overlay(float x, float y, float width, float height) {
      if (!Float.isFinite(x)
          || !Float.isFinite(y)
          || !Float.isFinite(width)
          || !Float.isFinite(height)
          || width <= 0f
          || height <= 0f) {
        throw new IllegalArgumentException("overlay bounds must be finite and positive");
      }
      return new Bounds(x, y, width, height);
    }

    public float x() {
      return x;
    }

    public float y() {
      return y;
    }

    public float width() {
      return width;
    }

    public float height() {
      return height;
    }

    public float right() {
      return x + width;
    }

    public float bottom() {
      return y + height;
    }

    /**
     * 在面板底部为辅助内容划出一块子区域。
     *
     * @param minimumStartOffset 距离面板顶部的优先起始偏移
     * @param minimumHeight 子区域允许出现的最小高度
     * @return 空间不足时为空，否则返回右下延伸的子区域
     */
    public Optional<Bounds> secondaryBelow(float minimumStartOffset, float minimumHeight) {
      if (!Float.isFinite(minimumStartOffset)
          || !Float.isFinite(minimumHeight)
          || minimumStartOffset < 0f
          || minimumHeight <= 0f) {
        throw new IllegalArgumentException("secondary pane bounds must be finite and positive");
      }
      if (minimumStartOffset + minimumHeight > height) {
        return Optional.empty();
      }
      return Optional.of(new Bounds(x, y + minimumStartOffset, width, height - minimumStartOffset));
    }
  }
}
