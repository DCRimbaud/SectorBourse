/*
 * 职责：把 0.10.0 单行交易命令栏解析为互不重叠的导航、行业、预留入口和右侧账户动作几何。
 * 输入/输出：逻辑宽高与导航项宽度输出 header 本地坐标，不读取游戏状态、本地化或业务数据。
 * 不变量：导航槽、行业条与预留入口从左向右排列；时间、资金、舷窗和关闭固定在右侧；
 *         每个子节点都落在自身命中区。标准 1920 母版保持目标截图尺寸，较窄视口只收缩行业条。
 * 失败语义：非有限尺寸、过低高度或无法保留最小行业/账户可读宽度时立即拒绝解析。
 */
package org.sectorbourse.ui;

/** 交易工作台单行命令栏的不可变几何。 */
public final class TradingWorkstationHeaderLayoutV1 {
  public static final float NAVIGATION_MARGIN = 6f;
  public static final float NAVIGATION_ITEM_WIDTH_ZH = 55f;
  public static final float NAVIGATION_ITEM_WIDTH_EN = 62f;
  public static final float NAVIGATION_ITEM_GAP = 4f;
  public static final float NAVIGATION_HORIZONTAL_PADDING = 4f;
  public static final float NAVIGATION_VERTICAL_INSET = 5f;
  public static final float NAVIGATION_BUTTON_VERTICAL_INSET = 4f;

  // 顶栏原先把行业条限制在 430px，字号提升后会迫使四列各缩到 105px，四字行业名与涨幅
  // 只能互相挤压。加宽到 520px 正好利用“指数”和“时间”之间原有的大段空白，不改变右侧卡片。
  public static final float SECTOR_WIDTH = 520f;
  public static final float MIN_SECTOR_WIDTH = 128f;
  public static final float SECTOR_GAP = 8f;
  public static final float TRADE_DIRECTOR_WIDTH = 68f;
  // 英文 “Indices” 在 14px 正文字号下加按钮内边距超过旧 54px；扩到 72px 保持原中文布局
  // 不跳字，同时让宽屏英文入口无需缩写或省略号。
  public static final float INDEX_WIDTH = 72f;
  public static final float FUTURE_GAP = 4f;
  public static final float FUTURE_TO_RIGHT_GAP = 6f;

  public static final float RIGHT_MARGIN = 8f;
  public static final float TIME_WIDTH = 128f;
  // 两组“标签 + 右对齐金额”各占 5/9 宽度；370px 保证 824.20K cr 这类完整金额不再省略。
  public static final float ACCOUNT_WIDTH = 370f;
  // 英文 Porthole 与 Close [ESC] 在提升正文后分别需要约 64px/96px 含内边距；
  // 宽屏只扩到 72px/104px，旧 60px/82px 只作为最小宽度合成视口的紧凑回退值。
  public static final float PORTHOLE_WIDTH = 72f;
  public static final float CLOSE_WIDTH = 104f;
  public static final float CARD_GAP = 8f;
  public static final float ACTION_GAP = 6f;

  public static final float COMPACT_TIME_WIDTH = 116f;
  public static final float COMPACT_ACCOUNT_WIDTH = 315f;
  // 最小支持宽度 1170 下，英文五项导航、行业条和右侧动作同时保留时只能回收 31px 资金宽度。
  // 284px 是该边界仍能放下“标签 + 右对齐金额”的最小值；1366 及以上仍使用 315px 完整紧凑卡。
  public static final float COMPACT_MIN_ACCOUNT_WIDTH = 284f;
  public static final float COMPACT_INDEX_WIDTH = 54f;
  public static final float COMPACT_PORTHOLE_WIDTH = 54f;
  public static final float COMPACT_CLOSE_WIDTH = 74f;
  public static final float COMPACT_GAP = 6f;

  public static final float CARD_VERTICAL_INSET = 4f;
  public static final float ACTION_VERTICAL_INSET = 7f;
  public static final float CONTENT_SIDE_INSET = 4f;

  /** 顶栏内独立 hover 与命中槽位；NONE 表示装甲面板的空隙。 */
  public enum SlotV1 {
    NAVIGATION,
    TICKER,
    TRADE_DIRECTOR,
    INDEX,
    TIME,
    ACCOUNT,
    PORTHOLE,
    CLOSE,
    NONE
  }

  private final TradingWorkstationLayoutV1.Bounds navigation;
  private final TradingWorkstationLayoutV1.Bounds ticker;
  private final TradingWorkstationLayoutV1.Bounds tradeDirector;
  private final TradingWorkstationLayoutV1.Bounds index;
  private final TradingWorkstationLayoutV1.Bounds time;
  private final TradingWorkstationLayoutV1.Bounds account;
  private final TradingWorkstationLayoutV1.Bounds porthole;
  private final TradingWorkstationLayoutV1.Bounds close;

  private TradingWorkstationHeaderLayoutV1(
      TradingWorkstationLayoutV1.Bounds navigation,
      TradingWorkstationLayoutV1.Bounds ticker,
      TradingWorkstationLayoutV1.Bounds tradeDirector,
      TradingWorkstationLayoutV1.Bounds index,
      TradingWorkstationLayoutV1.Bounds time,
      TradingWorkstationLayoutV1.Bounds account,
      TradingWorkstationLayoutV1.Bounds porthole,
      TradingWorkstationLayoutV1.Bounds close) {
    this.navigation = navigation;
    this.ticker = ticker;
    this.tradeDirector = tradeDirector;
    this.index = index;
    this.time = time;
    this.account = account;
    this.porthole = porthole;
    this.close = close;
  }

  /**
   * 解析五个中文宽度导航项的标准命令栏。
   *
   * <p>保留该重载供壳层布局与测试使用；retained Header 知道真实标签时改用显式项宽重载。
   */
  public static TradingWorkstationHeaderLayoutV1 resolve(float width, float height) {
    return resolve(width, height, NAVIGATION_ITEM_WIDTH_ZH, 5);
  }

  /** 按中文/英文推荐导航项宽度解析五项命令栏。 */
  public static TradingWorkstationHeaderLayoutV1 resolve(
      float width, float height, boolean wideNavigationLabels) {
    return resolve(
        width,
        height,
        wideNavigationLabels ? NAVIGATION_ITEM_WIDTH_EN : NAVIGATION_ITEM_WIDTH_ZH,
        5);
  }

  /**
   * 根据真实导航项数量和首选宽度解析单行命令栏。
   *
   * <p>1920 母版严格保留目标几何：导航槽、430 行业条、68/54 预留入口，以及右侧 128/330/60/82
   * 四段。宽度不足时固定右侧卡片的紧凑尺寸并压缩行业条，避免返回重叠矩形。
   */
  public static TradingWorkstationHeaderLayoutV1 resolve(
      float width, float height, float navigationItemWidth, int navigationItemCount) {
    if (!Float.isFinite(width)
        || !Float.isFinite(height)
        || !Float.isFinite(navigationItemWidth)
        || width <= 0f
        || height <= 0f
        || navigationItemWidth < 40f
        || navigationItemCount < 1) {
      throw new IllegalArgumentException("header dimensions and navigation geometry must be valid");
    }
    float cardHeight = height - CARD_VERTICAL_INSET * 2f;
    float actionHeight = height - ACTION_VERTICAL_INSET * 2f;
    float navigationHeight = height - NAVIGATION_VERTICAL_INSET * 2f;
    if (actionHeight < 20f || navigationHeight < 24f) {
      throw new IllegalArgumentException("header is too short for command controls");
    }

    float navigationWidth =
        navigationItemCount * navigationItemWidth
            + (navigationItemCount - 1) * NAVIGATION_ITEM_GAP
            + NAVIGATION_HORIZONTAL_PADDING * 2f;
    float navigationX = NAVIGATION_MARGIN;
    float tickerX = navigationX + navigationWidth + SECTOR_GAP;

    float timeWidth = TIME_WIDTH;
    float accountWidth = ACCOUNT_WIDTH;
    float indexWidth = INDEX_WIDTH;
    float portholeWidth = PORTHOLE_WIDTH;
    float closeWidth = CLOSE_WIDTH;
    float cardGap = CARD_GAP;
    float actionGap = ACTION_GAP;
    float rightSpan =
        timeWidth + cardGap + accountWidth + cardGap + portholeWidth + actionGap + closeWidth;
    float fullRightStart = width - RIGHT_MARGIN - rightSpan;
    float fullTickerWidth =
        fullRightStart
            - tickerX
            - SECTOR_GAP
            - TRADE_DIRECTOR_WIDTH
            - FUTURE_GAP
            - INDEX_WIDTH
            - FUTURE_TO_RIGHT_GAP;
    if (fullTickerWidth < 360f) {
      timeWidth = COMPACT_TIME_WIDTH;
      accountWidth = COMPACT_ACCOUNT_WIDTH;
      indexWidth = COMPACT_INDEX_WIDTH;
      portholeWidth = COMPACT_PORTHOLE_WIDTH;
      closeWidth = COMPACT_CLOSE_WIDTH;
      cardGap = COMPACT_GAP;
      actionGap = COMPACT_GAP;
      rightSpan =
          timeWidth + cardGap + accountWidth + cardGap + portholeWidth + actionGap + closeWidth;
    }

    float rightStart = width - RIGHT_MARGIN - rightSpan;
    float tickerAvailable =
        rightStart
            - tickerX
            - SECTOR_GAP
            - TRADE_DIRECTOR_WIDTH
            - FUTURE_GAP
            - indexWidth
            - FUTURE_TO_RIGHT_GAP;
    float tickerWidth = Math.min(SECTOR_WIDTH, tickerAvailable);
    if (tickerWidth < MIN_SECTOR_WIDTH && accountWidth > COMPACT_MIN_ACCOUNT_WIDTH) {
      // 窗口缩到最小时优先守住导航、账户动作和行业条的最小可读宽度；只回收账户卡的弹性部分，
      // 不压缩导航点击区或行业条，避免 1170 宽英文界面重新出现重叠或不可读槽位。
      float deficit = MIN_SECTOR_WIDTH - tickerWidth;
      accountWidth = Math.max(COMPACT_MIN_ACCOUNT_WIDTH, accountWidth - deficit);
      rightSpan =
          timeWidth + cardGap + accountWidth + cardGap + portholeWidth + actionGap + closeWidth;
      rightStart = width - RIGHT_MARGIN - rightSpan;
      tickerAvailable =
          rightStart
              - tickerX
              - SECTOR_GAP
              - TRADE_DIRECTOR_WIDTH
              - FUTURE_GAP
              - indexWidth
              - FUTURE_TO_RIGHT_GAP;
      tickerWidth = Math.min(SECTOR_WIDTH, tickerAvailable);
    }
    if (tickerWidth < MIN_SECTOR_WIDTH) {
      throw new IllegalArgumentException(
          "header cannot keep readable navigation, sector and account regions: " + tickerWidth);
    }

    float cardY = CARD_VERTICAL_INSET;
    float actionY = ACTION_VERTICAL_INSET;
    float navigationY = NAVIGATION_VERTICAL_INSET;
    float tradeDirectorX = tickerX + tickerWidth + SECTOR_GAP;
    float indexX = tradeDirectorX + TRADE_DIRECTOR_WIDTH + FUTURE_GAP;
    float timeX = rightStart;
    float accountX = timeX + timeWidth + cardGap;
    float portholeX = accountX + accountWidth + cardGap;
    float closeX = portholeX + portholeWidth + actionGap;

    return new TradingWorkstationHeaderLayoutV1(
        bounds(navigationX, navigationY, navigationWidth, navigationHeight),
        bounds(tickerX, cardY, tickerWidth, cardHeight),
        bounds(tradeDirectorX, actionY, TRADE_DIRECTOR_WIDTH, actionHeight),
        bounds(indexX, actionY, indexWidth, actionHeight),
        bounds(timeX, cardY, timeWidth, cardHeight),
        bounds(accountX, cardY, accountWidth, cardHeight),
        bounds(portholeX, actionY, portholeWidth, actionHeight),
        bounds(closeX, actionY, closeWidth, actionHeight));
  }

  public TradingWorkstationLayoutV1.Bounds navigation() {
    return navigation;
  }

  public TradingWorkstationLayoutV1.Bounds ticker() {
    return ticker;
  }

  public TradingWorkstationLayoutV1.Bounds tradeDirector() {
    return tradeDirector;
  }

  public TradingWorkstationLayoutV1.Bounds index() {
    return index;
  }

  public TradingWorkstationLayoutV1.Bounds time() {
    return time;
  }

  public TradingWorkstationLayoutV1.Bounds account() {
    return account;
  }

  public TradingWorkstationLayoutV1.Bounds porthole() {
    return porthole;
  }

  public TradingWorkstationLayoutV1.Bounds close() {
    return close;
  }

  /** 返回指定点所在的命令栏槽；槽间缝隙和装甲空白返回 {@link SlotV1#NONE}。 */
  public SlotV1 slotAt(float x, float y) {
    if (contains(navigation, x, y)) {
      return SlotV1.NAVIGATION;
    }
    if (contains(ticker, x, y)) {
      return SlotV1.TICKER;
    }
    if (contains(tradeDirector, x, y)) {
      return SlotV1.TRADE_DIRECTOR;
    }
    if (contains(index, x, y)) {
      return SlotV1.INDEX;
    }
    if (contains(time, x, y)) {
      return SlotV1.TIME;
    }
    if (contains(account, x, y)) {
      return SlotV1.ACCOUNT;
    }
    if (contains(porthole, x, y)) {
      return SlotV1.PORTHOLE;
    }
    if (contains(close, x, y)) {
      return SlotV1.CLOSE;
    }
    return SlotV1.NONE;
  }

  private static TradingWorkstationLayoutV1.Bounds bounds(
      float x, float y, float width, float height) {
    return TradingWorkstationLayoutV1.Bounds.overlay(x, y, width, height);
  }

  private static boolean contains(TradingWorkstationLayoutV1.Bounds bounds, float x, float y) {
    return x >= bounds.x() && x <= bounds.right() && y >= bounds.y() && y <= bounds.bottom();
  }
}
