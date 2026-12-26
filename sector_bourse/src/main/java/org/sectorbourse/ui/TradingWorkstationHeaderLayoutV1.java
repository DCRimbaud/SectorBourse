/*
 * 职责：把单行全局命令栏解析为导航、时间、账户/风险和关闭四个独立圆角玻璃槽。
 * 边界：只计算 header 本地坐标和命中槽位，不读取游戏状态、不绘制、不执行动作。
 * 不变量：四段互不重叠；导航独占左侧，账户段吸收剩余宽度，常驻品牌不再占用任何槽位。
 * 失败语义：非有限尺寸、过低高度或无法保留可读账户宽度时拒绝解析。
 * 最近修改：2026-12-15。
 */
package org.sectorbourse.ui;

/** 单行交易工作台命令栏的四段式布局。 */
public final class TradingWorkstationHeaderLayoutV1 {
  public static final float OUTER_INSET = 4f;
  public static final float VERTICAL_INSET = 2f;
  public static final float SEGMENT_GAP = 6f;

  /** 槽位相对视口外缘的水平安全边距；运行时与预览共享。 */
  public static final float HORIZONTAL_MARGIN = 10f;

  /** 槽位内容避让圆角的内缩量。 */
  public static final float CONTENT_SIDE_INSET = 10f;

  public static final float NAVIGATION_WIDTH_RATIO = 0.62f;
  public static final float NAVIGATION_MIN_WIDTH = 590f;
  public static final float NAVIGATION_MAX_WIDTH = 1180f;
  public static final float TIME_WIDTH = 132f;
  public static final float CLOSE_WIDTH = 108f;
  public static final float MIN_ACCOUNT_WIDTH = 280f;
  public static final float SEGMENT_HEIGHT = 44f;

  /** 顶栏内的独立 hover 和命中槽位。 */
  public enum SlotV1 {
    NAVIGATION,
    TIME,
    ACCOUNT,
    CLOSE,
    NONE
  }

  private final TradingWorkstationLayoutV1.Bounds navigation;
  private final TradingWorkstationLayoutV1.Bounds time;
  private final TradingWorkstationLayoutV1.Bounds account;
  private final TradingWorkstationLayoutV1.Bounds close;

  private TradingWorkstationHeaderLayoutV1(
      TradingWorkstationLayoutV1.Bounds navigation,
      TradingWorkstationLayoutV1.Bounds time,
      TradingWorkstationLayoutV1.Bounds account,
      TradingWorkstationLayoutV1.Bounds close) {
    this.navigation = navigation;
    this.time = time;
    this.account = account;
    this.close = close;
  }

  /**
   * 解析一段式命令栏中的四个独立圆角槽。
   *
   * @param width 正有限 header 宽度
   * @param height 正有限 header 高度
   * @return 不重叠的四个槽位
   */
  public static TradingWorkstationHeaderLayoutV1 resolve(float width, float height) {
    if (!Float.isFinite(width) || !Float.isFinite(height)) {
      throw new IllegalArgumentException("header width and height must be finite");
    }
    float segmentHeight = Math.min(SEGMENT_HEIGHT, height - VERTICAL_INSET * 2f);
    if (segmentHeight <= 0f) {
      throw new IllegalArgumentException("header is too short for segmented controls");
    }
    float segmentY = Math.max(VERTICAL_INSET, (height - segmentHeight) * 0.5f);
    float timeWidth = TIME_WIDTH;
    float closeWidth = CLOSE_WIDTH;
    float nonNavigationMinimumWidth =
        HORIZONTAL_MARGIN * 2f + TIME_WIDTH + CLOSE_WIDTH + SEGMENT_GAP * 3f + MIN_ACCOUNT_WIDTH;
    float navigationWidth =
        Math.min(
            clamp(width * NAVIGATION_WIDTH_RATIO, NAVIGATION_MIN_WIDTH, NAVIGATION_MAX_WIDTH),
            Math.max(0f, width - nonNavigationMinimumWidth));

    float navigationX = HORIZONTAL_MARGIN;
    float timeX = navigationX + navigationWidth + SEGMENT_GAP;
    float accountX = timeX + timeWidth + SEGMENT_GAP;
    float closeX = width - HORIZONTAL_MARGIN - closeWidth;
    float accountWidth = closeX - SEGMENT_GAP - accountX;
    if (accountWidth < MIN_ACCOUNT_WIDTH) {
      throw new IllegalArgumentException(
          "header cannot keep a readable account segment: " + accountWidth);
    }

    return new TradingWorkstationHeaderLayoutV1(
        slot(navigationX, segmentY, navigationWidth, segmentHeight),
        slot(timeX, segmentY, timeWidth, segmentHeight),
        slot(accountX, segmentY, accountWidth, segmentHeight),
        slot(closeX, segmentY, closeWidth, segmentHeight));
  }

  /** 返回嵌入命令栏内部的导航槽，不再对应独立第二块面板。 */
  public TradingWorkstationLayoutV1.Bounds navigation() {
    return navigation;
  }

  public TradingWorkstationLayoutV1.Bounds time() {
    return time;
  }

  public TradingWorkstationLayoutV1.Bounds account() {
    return account;
  }

  public TradingWorkstationLayoutV1.Bounds close() {
    return close;
  }

  /**
   * 返回指定点所在槽位；gutter 和槽位外区域返回 {@link SlotV1#NONE}。
   *
   * @param x header 本地横坐标
   * @param y header 本地纵坐标
   * @return 最上层槽位
   */
  public SlotV1 slotAt(float x, float y) {
    if (contains(navigation, x, y)) {
      return SlotV1.NAVIGATION;
    }
    if (contains(time, x, y)) {
      return SlotV1.TIME;
    }
    if (contains(account, x, y)) {
      return SlotV1.ACCOUNT;
    }
    if (contains(close, x, y)) {
      return SlotV1.CLOSE;
    }
    return SlotV1.NONE;
  }

  private static TradingWorkstationLayoutV1.Bounds slot(
      float x, float y, float width, float height) {
    return TradingWorkstationLayoutV1.Bounds.overlay(x, y, width, height);
  }

  private static boolean contains(TradingWorkstationLayoutV1.Bounds bounds, float x, float y) {
    return x >= bounds.x() && x <= bounds.right() && y >= bounds.y() && y <= bounds.bottom();
  }

  private static float clamp(float value, float minimum, float maximum) {
    return Math.max(minimum, Math.min(maximum, value));
  }
}
