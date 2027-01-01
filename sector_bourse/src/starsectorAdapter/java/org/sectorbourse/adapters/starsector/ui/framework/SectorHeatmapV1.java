/*
 * 职责：把行业或公司权重布局为 squarified treemap，并以离散方向色绘制紧凑热力块。
 * 输入/输出：不可变 HeatmapTileV1 列表输出随 tile 数量增长的纵向高度、矩形边界与点击选择。
 * 不变量：矩形面积只由权重决定，不设会歪曲权重的业务面积下限；方块无圆角且互不重叠；
 *         方向色只来自当前 UiTheme（含 LunaLib 涨跌配色约定），文本使用深色中性前景；
 *         名称完整显示，放不下时整段省略文字但保留色块，绝不会用省略号冒充完整名称。
 * 边界：本节点只负责单页热力布局；全部公司的一次性滚动由外层 MarketScreenerView ScrollView 承担。
 * 失败语义：空列表高度仅含内边距；无回调时不触发选择；极小矩形不绘制文字。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;

/** 行业/公司权重热力图 retained 节点。 */
public final class SectorHeatmapV1 extends UiNode {
  /**
   * 自然高度按“名义网格”估算的单块高度。
   *
   * <p>它只决定页面滚动内容需要多高，不限制实际 treemap tile 的数量或面积；真实矩形由权重分配。
   */
  public static final int TILE_HEIGHT = 96;

  /** 名义网格行距，仅用于自然高度估算；实际树图间隙由矩形内缩产生。 */
  public static final int TILE_GAP = 8;

  /** 热力图内边距。 */
  public static final int PADDING = 4;

  private static final double SQUARIFY_RATIO = (1d + Math.sqrt(5d)) / 2d;
  private static final String UI_FONT = "insignia15LTaa";
  private static final String COMPACT_FONT = "default";

  // 同一视图模式内快照刷新只替换不可变 tile 列表并复用当前节点；结构切换仍由外层重建整棵树。
  private List<MarketScreenerContentV1.HeatmapTileV1> tiles;
  private final MarketScreenerContentV1.HeatmapListener listener;
  private List<UiRect> tileBounds = Collections.emptyList();
  // 记录最近一次树图几何的来源，用于同权重行情刷新时跳过重复 squarify；只比较布局身份与面积权重。
  private List<MarketScreenerContentV1.HeatmapTileV1> laidOutTiles = Collections.emptyList();
  private UiRect laidOutContent = UiRect.EMPTY;
  // 外层 ScrollView 只累计平移量，不再为几百个公司每滚一格重建整份矩形列表；读取与绘制时再叠加该偏移。
  private float treeOffsetX;
  private float treeOffsetY;
  // 每个 tile 按序号缓存最近一次完整文本排版；滚动、悬停和涨跌色变化只要文字与矩形尺寸未变就无需重新拆词测量。
  private TileTextCacheV1[] tileTextCaches = new TileTextCacheV1[0];
  private int hoveredIndex = -1;
  private int pressedIndex = -1;
  private int focusIndex;
  private boolean focused;

  /** 无行业选择消费者时仅作装饰性热度图，不属于交互控件。 */
  public boolean isInteractive() {
    return listener != null;
  }

  /** 返回当前是否存在可被 Enter/Space 激活的键盘焦点 tile。 */
  public boolean hasFocusedTile() {
    return listener != null && focusIndex >= 0 && focusIndex < tiles.size();
  }

  /** 返回释放点是否会激活当前按下的同一 tile；取消释放不触发动作观察。 */
  public boolean activatesAt(float x, float y) {
    return listener != null && pressedIndex >= 0 && indexAt(x, y) == pressedIndex;
  }

  /** 使用不可变 tile 列表创建热力图节点。 */
  public SectorHeatmapV1(
      UiStyle style,
      List<MarketScreenerContentV1.HeatmapTileV1> tiles,
      MarketScreenerContentV1.HeatmapListener listener) {
    super(style);
    List<MarketScreenerContentV1.HeatmapTileV1> copied = copyTiles(tiles);
    this.tiles = copied;
    tileTextCaches = new TileTextCacheV1[copied.size()];
    this.listener = listener;
    focusIndex = initialFocusIndex(copied);
  }

  /**
   * 原地替换同结构热力块，复用当前绘制节点与滚动视口。
   *
   * <p>行情快照变化可能同时改变涨跌色、选中公司和涨跌幅，而月和月内权重保持一致。此处先完整 校验并复制候选列表，再一次性替换；只有 tile 顺序、数量或权重改变时才清空几何并请求重排，
   * 否则沿用现有矩形并只更新文字与颜色，避免每个市场 tick 重复执行 squarify。焦点优先保持 在同一 sectorId，其次落到新选中项或首项。
   */
  void updateTiles(List<MarketScreenerContentV1.HeatmapTileV1> nextTiles) {
    List<MarketScreenerContentV1.HeatmapTileV1> copied = copyTiles(nextTiles);
    boolean geometryChanged = !sameGeometry(tiles, copied);
    String focusedSectorId =
        focusIndex >= 0 && focusIndex < tiles.size() ? tiles.get(focusIndex).sectorId() : "";
    int selected = initialFocusIndex(copied);
    if (!focusedSectorId.isEmpty()) {
      for (int index = 0; index < copied.size(); index++) {
        if (copied.get(index).sectorId().equals(focusedSectorId)) {
          selected = index;
          break;
        }
      }
    }
    tiles = copied;
    if (tileTextCaches.length != copied.size()) {
      // 数量变化会触发重新布局；缓存数组仅按当前数量重建，同尺寸快照继续复用每项排版结果。
      tileTextCaches = new TileTextCacheV1[copied.size()];
    }
    focusIndex = selected;
    if (geometryChanged) {
      hoveredIndex = -1;
      pressedIndex = -1;
      tileBounds = Collections.emptyList();
      laidOutTiles = Collections.emptyList();
      laidOutContent = UiRect.EMPTY;
      treeOffsetX = 0f;
      treeOffsetY = 0f;
      invalidateLayout();
    } else {
      // 几何不变且数量相同，鼠标仍停在同一矩形上时可以保留悬停/按压态，避免行情刷新造成闪烁。
      if (hoveredIndex >= tiles.size()) {
        hoveredIndex = -1;
      }
      if (pressedIndex >= tiles.size()) {
        pressedIndex = -1;
      }
    }
  }

  /** 按可用宽度返回稳定列数；母版与整图缩放共用同一结构。 */
  public static int columnsForWidth(int width) {
    if (width >= 1040) {
      return 4;
    }
    if (width >= 760) {
      return 3;
    }
    if (width >= 480) {
      return 2;
    }
    return 1;
  }

  /** 返回当前 measure/layout 后的 tile 数量。 */
  public int tileCount() {
    return tiles.size();
  }

  /** 返回指定 tile 的父级局部边界；越界返回空矩形。 */
  public UiRect tileBounds(int index) {
    if (index < 0 || index >= tileBounds.size()) {
      return UiRect.EMPTY;
    }
    UiRect local = tileBounds.get(index);
    if (treeOffsetX == 0f && treeOffsetY == 0f) {
      // 未滚动时直接返回缓存对象，保持同权重行情刷新不换几何对象的既有契约，也不产生额外分配。
      return local;
    }
    return translateRect(local, treeOffsetX, treeOffsetY);
  }

  public List<MarketScreenerContentV1.HeatmapTileV1> tiles() {
    return tiles;
  }

  /**
   * 外层 ScrollView 滚动时同步平移已经缓存的树图几何。
   *
   * <p>{@link #tileBounds} 保存上一次布局得到的基准坐标，{@code UiNode} 基类只移动节点自身的 {@code bounds}。
   * 这里只累计整棵树相对基准几何的偏移，绘制、命中与对外查询时再叠加，不重建数百个矩形，也不重新执行 squarify、 不改变权重/排序/焦点索引；因此滚动热路径保持常量级、零集合分配。
   */
  @Override
  void translateTree(float deltaX, float deltaY) {
    if ((deltaX == 0f && deltaY == 0f) || !Float.isFinite(deltaX) || !Float.isFinite(deltaY)) {
      return;
    }
    super.translateTree(deltaX, deltaY);
    treeOffsetX += deltaX;
    treeOffsetY += deltaY;
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    int padding = style().padding();
    int availableWidth =
        widthSpec.mode() == MeasureSpec.Mode.UNSPECIFIED ? 960 : Math.max(1, widthSpec.size());
    int innerWidth = Math.max(1, availableWidth - padding * 2);
    int columns = columnsForWidth(innerWidth);
    int rows = tiles.isEmpty() ? 0 : (tiles.size() + columns - 1) / columns;
    int desiredWidth = availableWidth;
    int desiredHeight = padding * 2 + rows * TILE_HEIGHT + Math.max(0, rows - 1) * TILE_GAP;
    return UiSizing.resolve(style(), widthSpec, heightSpec, desiredWidth, desiredHeight);
  }

  @Override
  protected void onLayout(UiRect assignedBounds) {
    UiBoxes.Box content = UiBoxes.contentBox(assignedBounds, style().padding());
    if (tiles.isEmpty() || !content.isPositive()) {
      tileBounds = Collections.emptyList();
      laidOutTiles = Collections.emptyList();
      laidOutContent = UiRect.EMPTY;
      treeOffsetX = 0f;
      treeOffsetY = 0f;
      return;
    }
    UiRect contentBounds = UiRect.of(content.x(), content.y(), content.width(), content.height());
    if (tileBounds.size() == tiles.size()
        && laidOutContent.equals(contentBounds)
        && sameGeometry(laidOutTiles, tiles)) {
      // 父级可能因摘要或排行文字变化重新布局，但热力块数量、顺序、权重和可用矩形都未变时可复用结果。
      return;
    }
    List<TreemapItem> items = new ArrayList<TreemapItem>(tiles.size());
    double rawTotal = 0d;
    for (int index = 0; index < tiles.size(); index++) {
      double weight = tiles.get(index).weight();
      if (!Double.isFinite(weight) || weight <= 0d) {
        throw new IllegalStateException("heatmap tile weight must be finite and positive");
      }
      rawTotal += weight;
      items.add(new TreemapItem(index, weight));
    }
    if (!Double.isFinite(rawTotal) || rawTotal <= 0d) {
      throw new IllegalStateException("heatmap weight total must be finite and positive");
    }
    items.sort(
        Comparator.comparingDouble((TreemapItem item) -> item.weight)
            .reversed()
            .thenComparingInt(item -> item.tileIndex));
    List<UiRect> laidOut =
        new ArrayList<UiRect>(Collections.<UiRect>nCopies(tiles.size(), UiRect.EMPTY));
    squarify(
        items,
        content.x(),
        content.y(),
        content.x() + content.width(),
        content.y() + content.height(),
        rawTotal,
        laidOut);
    for (int index = 0; index < laidOut.size(); index++) {
      laidOut.set(index, insetTreemapRect(laidOut.get(index)));
    }
    tileBounds = Collections.unmodifiableList(laidOut);
    laidOutTiles = tiles;
    laidOutContent = contentBounds;
    // ScrollView 每次布局都会把当前 scrollY 直接写进 assignedBounds；重新生成的基准几何已经落在当前位置。
    treeOffsetX = 0f;
    treeOffsetY = 0f;
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    UiTheme.Colors colors = context.theme().colors();
    UiRect clip = context.currentClipBounds();
    boolean hasClip = clip != null;
    if (hasClip && !clip.isPositive()) {
      return;
    }
    for (int index = 0; index < tileBounds.size(); index++) {
      UiRect local = tileBounds.get(index);
      if (!local.isPositive()) {
        continue;
      }
      UiRect rect;
      if (hasClip) {
        // 实机和 Java2D 都已暴露当前裁剪交集时，先用标量坐标判断可见性；只有真正进入视口的几十块才创建绘制矩形。
        float x = local.x() + treeOffsetX;
        float y = local.y() + treeOffsetY;
        float right = x + local.width();
        float bottom = y + local.height();
        if (x >= clip.right() || right <= clip.x() || y >= clip.bottom() || bottom <= clip.y()) {
          continue;
        }
        rect =
            treeOffsetX == 0f && treeOffsetY == 0f
                ? local
                : UiRect.of(x, y, local.width(), local.height());
      } else {
        rect =
            treeOffsetX == 0f && treeOffsetY == 0f
                ? local
                : translateRect(local, treeOffsetX, treeOffsetY);
      }
      // 几百家公司时屏幕只覆盖少量色块；必须让裁剪判定先拦住离屏矩形，
      // 否则滚动每一档都会为整张树图触发 fill/stroke/文字布局，抵消滚动视口本身的性能收益。
      if (!hasClip && !context.intersectsClip(rect)) {
        continue;
      }
      paintTile(context, colors, index, tiles.get(index), rect);
    }
  }

  @Override
  public boolean handleInput(UiInputEventV1 event) {
    Objects.requireNonNull(event, "event");
    if (tiles.isEmpty()) {
      return false;
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_MOVE) {
      int next = indexAt(event.x(), event.y());
      boolean changed = next != hoveredIndex;
      if (next != hoveredIndex) {
        hoveredIndex = next;
      }
      if (changed) {
        invalidate(bounds());
      }
      return false;
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_DOWN) {
      int hit = indexAt(event.x(), event.y());
      if (hit < 0) {
        return false;
      }
      pressedIndex = hit;
      focusIndex = hit;
      hoveredIndex = hit;
      invalidate(bounds());
      return true;
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_UP && pressedIndex >= 0) {
      int released = indexAt(event.x(), event.y());
      int activated = released == pressedIndex ? pressedIndex : -1;
      pressedIndex = -1;
      invalidate(bounds());
      if (activated >= 0) {
        activate(activated);
      }
      return true;
    }
    if (event.kind() != UiInputEventV1.Kind.KEY_DOWN) {
      return false;
    }
    int key = event.keyCode();
    if (key == UiInputEventV1.KEY_LEFT) {
      moveFocus(-1, 0);
      return true;
    }
    if (key == UiInputEventV1.KEY_RIGHT) {
      moveFocus(1, 0);
      return true;
    }
    if (key == UiInputEventV1.KEY_UP) {
      moveFocus(0, -1);
      return true;
    }
    if (key == UiInputEventV1.KEY_DOWN) {
      moveFocus(0, 1);
      return true;
    }
    if (key == UiInputEventV1.KEY_ENTER || key == UiInputEventV1.KEY_SPACE) {
      if (focusIndex >= 0 && focusIndex < tiles.size()) {
        activate(focusIndex);
      }
      return true;
    }
    return false;
  }

  @Override
  protected void onPointerCaptureCancelled() {
    if (pressedIndex < 0) {
      return;
    }
    pressedIndex = -1;
    invalidate(bounds());
  }

  @Override
  protected void onPointerExit() {
    if (hoveredIndex == -1 && pressedIndex < 0) {
      return;
    }
    hoveredIndex = -1;
    pressedIndex = -1;
    invalidate(bounds());
  }

  @Override
  protected void onFocusChanged(boolean nextFocused) {
    focused = nextFocused;
    invalidate(bounds());
  }

  @Override
  protected boolean usesRootFocusRing() {
    return false;
  }

  private void paintTile(
      UiRenderContext context,
      UiTheme.Colors colors,
      int index,
      MarketScreenerContentV1.HeatmapTileV1 tile,
      UiRect rect) {
    if (!rect.isPositive()) {
      return;
    }
    boolean selected = tile.selected();
    boolean keyboardFocused = focused && index == focusIndex;
    boolean emphasized = selected || keyboardFocused;
    boolean hovered = index == hoveredIndex;
    boolean pressed = index == pressedIndex;
    UiSemanticToneV1 semantic = tile.tone().semanticTone();
    boolean directional = semantic.isDirectional();
    // 方向实块完全由活动主题派生；三档离散强度只表达幅度，不做连续渐变。
    int neutralFill = colors.surfaceAlternate();
    if (emphasized || hovered) {
      neutralFill = UiRoundedGlassPaintV1.grooveFill(colors);
    }
    if (pressed) {
      neutralFill = TradingWorkstationPaletteV1.mixRgb(neutralFill, colors.border(), 0.24f);
    }
    int baseFill =
        directional
            ? colors.directionalFill(semantic, tile.intensity(), pressed)
            // 0% 或待数据的中性块不能用与面板相同的纯白，否则新档整张热力图会像没画出来。
            : neutralFill;
    int directionalInk = directional ? colors.directionalInk(baseFill) : colors.text();
    // 行情热力图采用交易所式直角色块，圆角只保留给普通卡片与控件。
    context.fill(rect, baseFill, 1f);
    if (rect.width() >= 2f && rect.height() >= 2f) {
      context.stroke(
          rect,
          emphasized ? colors.focus() : colors.border(),
          emphasized ? 2f : hovered ? 1.4f : 1f,
          emphasized ? 1f : 0.78f);
    }

    float horizontalInset = Math.min(12f, Math.max(2f, rect.width() * 0.06f));
    float verticalInset = Math.min(10f, Math.max(2f, rect.height() * 0.07f));
    if (rect.width() <= horizontalInset * 2f + 2f || rect.height() <= verticalInset * 2f + 2f) {
      return;
    }
    UiRect content =
        UiRect.of(
            rect.x() + horizontalInset,
            rect.y() + verticalInset,
            Math.max(1f, rect.width() - horizontalInset * 2f),
            Math.max(1f, rect.height() - verticalInset * 2f));
    context.pushClip(content);
    try {
      // 只保留对象名与周期涨跌幅；放不下完整名称时宁可整段不画，也不省略后伪装成完整名称。
      String displayName = context.displayText(tile.name());
      String displayReturn = context.displayText(tile.returnText());
      TileTextCacheV1 cache = tileTextCaches[index];
      if (cache == null) {
        cache = new TileTextCacheV1();
        tileTextCaches[index] = cache;
      }
      if (!cache.matches(context, displayName, displayReturn, content.width(), content.height())) {
        // 只有文字、主题或块尺寸真实变化时才测量、拆词与分行；滚动和悬停重绘直接复用相对排版结果。
        cache.rebuild(context, displayName, displayReturn, content.width(), content.height());
      }
      if (cache.placements.length == 0) {
        return;
      }
      int primaryText = directional ? directionalInk : colors.text();
      int valueText = directional ? directionalInk : colors.focus();
      for (TileTextPlacementV1 placement : cache.placements) {
        context.drawText(
            placement.text,
            UiRect.of(
                content.x() + placement.offsetX,
                content.y() + placement.offsetY,
                placement.width,
                placement.height),
            placement.font,
            placement.valueText ? valueText : primaryText,
            1f,
            placement.alignment);
      }
    } finally {
      context.popClip();
    }
  }

  private void activate(int index) {
    if (listener != null && index >= 0 && index < tiles.size()) {
      listener.selected(tiles.get(index).sectorId());
    }
  }

  /**
   * 在树图几何上按方向寻找最近的相邻 tile。
   *
   * <p>树图不再有固定行列，不能再用 index ± columns 导航；得分同时惩罚沿轴距离与垂直偏离， 没有同方向候选时保持原焦点。
   */
  private void moveFocus(int directionX, int directionY) {
    if (tiles.isEmpty()) {
      return;
    }
    int origin = Math.max(0, Math.min(tiles.size() - 1, focusIndex));
    if (origin >= tileBounds.size()) {
      return;
    }
    UiRect current = tileBounds.get(origin);
    if (!current.isPositive()) {
      return;
    }
    float currentX = current.x() + current.width() * 0.5f + treeOffsetX;
    float currentY = current.y() + current.height() * 0.5f + treeOffsetY;
    int best = origin;
    double bestScore = Double.POSITIVE_INFINITY;
    for (int index = 0; index < tileBounds.size(); index++) {
      if (index == origin) {
        continue;
      }
      UiRect candidate = tileBounds.get(index);
      if (!candidate.isPositive()) {
        continue;
      }
      float candidateX = candidate.x() + candidate.width() * 0.5f + treeOffsetX;
      float candidateY = candidate.y() + candidate.height() * 0.5f + treeOffsetY;
      float deltaX = candidateX - currentX;
      float deltaY = candidateY - currentY;
      float forward = deltaX * directionX + deltaY * directionY;
      if (forward <= 0.5f) {
        continue;
      }
      float sideways = Math.abs(directionX != 0 ? deltaY : deltaX);
      double score = forward + sideways * 2.5d;
      if (score < bestScore) {
        bestScore = score;
        best = index;
      }
    }
    if (best != focusIndex) {
      focusIndex = best;
      ensureFocusedTileVisible();
      invalidate(bounds());
    }
  }

  /**
   * 键盘焦点移动到外层滚动视口之外时，按最小距离滚动最近的祖先 ScrollView。
   *
   * <p>热力图在一个节点内管理全部色块，UiRoot 的焦点目标始终是整张图而不是每个色块；若不主动同步，
   * 数百家公司时方向键会把焦点移到屏外矩形，回车将选中看不见的公司。这里仅在焦点矩形完整越过视口上沿或 下沿时滚动差额，已经可见的色块不会触发滚动，避免方向键导致页面无意义跳动。
   */
  private void ensureFocusedTileVisible() {
    if (focusIndex < 0 || focusIndex >= tileBounds.size()) {
      return;
    }
    UiRect focused = tileBounds(focusIndex);
    if (!focused.isPositive()) {
      return;
    }
    UiContainer parent = parentNode();
    ScrollView scroll = null;
    while (parent != null) {
      if (parent instanceof ScrollView) {
        scroll = (ScrollView) parent;
        break;
      }
      parent = parent.parentNode();
    }
    if (scroll == null) {
      return;
    }
    UiRect viewport = scroll.contentViewport();
    if (!viewport.isPositive()) {
      return;
    }
    int delta = 0;
    if (focused.y() < viewport.y()) {
      delta = (int) Math.floor(focused.y() - viewport.y());
    } else if (focused.bottom() > viewport.bottom()) {
      delta = (int) Math.ceil(focused.bottom() - viewport.bottom());
    }
    if (delta != 0) {
      scroll.scrollBy(delta);
    }
  }

  private int indexAt(float x, float y) {
    float localX = x - treeOffsetX;
    float localY = y - treeOffsetY;
    for (int index = 0; index < tileBounds.size(); index++) {
      if (tileBounds.get(index).contains(localX, localY)) {
        return index;
      }
    }
    return -1;
  }

  private static boolean fits(
      UiRenderContext context, String text, String font, float maximumWidth) {
    return text != null
        && !text.isEmpty()
        && maximumWidth > 0f
        && context.textWidth(text, font) <= maximumWidth + 0.5f;
  }

  /**
   * 按词边界把完整名称拆成不超过 {@code maxLines} 的行。
   *
   * <p>任何一行都按真实像素宽度测量，放不下整段时返回空列表；绝不返回被截断的名称。
   */
  private static List<String> wrapComplete(
      UiRenderContext context, String text, String font, float maximumWidth, int maxLines) {
    if (text == null || text.trim().isEmpty() || maximumWidth <= 0f || maxLines <= 0) {
      return Collections.emptyList();
    }
    List<String> lines = new ArrayList<String>();
    StringBuilder current = new StringBuilder();
    int cursor = 0;
    while (cursor < text.length()) {
      // 手写空白扫描替代每次绘制都编译/运行的 split 正则和中间数组；缓存失效时也只为真实词项创建子串。
      while (cursor < text.length()) {
        int codePoint = text.codePointAt(cursor);
        if (!Character.isWhitespace(codePoint)) {
          break;
        }
        cursor += Character.charCount(codePoint);
      }
      if (cursor >= text.length()) {
        break;
      }
      int wordStart = cursor;
      while (cursor < text.length()) {
        int codePoint = text.codePointAt(cursor);
        if (Character.isWhitespace(codePoint)) {
          break;
        }
        cursor += Character.charCount(codePoint);
      }
      String word = text.substring(wordStart, cursor);
      if (current.length() > 0) {
        String candidate = current + " " + word;
        if (fits(context, candidate, font, maximumWidth)) {
          current.setLength(0);
          current.append(candidate);
          continue;
        }
        lines.add(current.toString());
        current.setLength(0);
      }
      if (fits(context, word, font, maximumWidth)) {
        current.append(word);
        continue;
      }
      // 拉丁单词不拆字母硬断行，窄块放不下时直接不画名称；中文可按汉字自然折行。
      if (containsLatinLetter(word) && !containsHan(word)) {
        return Collections.emptyList();
      }
      List<String> chunks = splitLongToken(context, word, font, maximumWidth);
      if (chunks.isEmpty()) {
        return Collections.emptyList();
      }
      for (int index = 0; index < chunks.size(); index++) {
        if (index + 1 < chunks.size()) {
          lines.add(chunks.get(index));
        } else {
          current.append(chunks.get(index));
        }
      }
    }
    if (current.length() > 0) {
      lines.add(current.toString());
    }
    if (lines.isEmpty() || lines.size() > maxLines) {
      return Collections.emptyList();
    }
    for (String line : lines) {
      if (!fits(context, line, font, maximumWidth)) {
        return Collections.emptyList();
      }
    }
    return Collections.unmodifiableList(lines);
  }

  private static List<String> splitLongToken(
      UiRenderContext context, String token, String font, float maximumWidth) {
    List<String> chunks = new ArrayList<String>();
    int cursor = 0;
    while (cursor < token.length()) {
      int low = 1;
      int high = token.codePointCount(cursor, token.length());
      int best = 0;
      while (low <= high) {
        int middle = (low + high) >>> 1;
        int end = token.offsetByCodePoints(cursor, middle);
        if (fits(context, token.substring(cursor, end), font, maximumWidth)) {
          best = middle;
          low = middle + 1;
        } else {
          high = middle - 1;
        }
      }
      if (best <= 0) {
        return Collections.emptyList();
      }
      int end = token.offsetByCodePoints(cursor, best);
      chunks.add(token.substring(cursor, end));
      cursor = end;
    }
    // 均衡相邻块的字数，避免中文名称出现“六个字 + 一个字”的孤字换行。
    for (int index = 0; index + 1 < chunks.size(); index++) {
      String first = chunks.get(index);
      String second = chunks.get(index + 1);
      while (first.codePointCount(0, first.length())
          > second.codePointCount(0, second.length()) + 1) {
        int moveStart = first.offsetByCodePoints(first.length(), -1);
        String left = first.substring(0, moveStart);
        String right = first.substring(moveStart) + second;
        if (!fits(context, right, font, maximumWidth)) {
          break;
        }
        first = left;
        second = right;
      }
      chunks.set(index, first);
      chunks.set(index + 1, second);
    }
    return chunks;
  }

  /**
   * 单个热力块的相对文本排版缓存。
   *
   * <p>缓存键只包含活动主题身份、显示后的名称/涨跌幅以及可用内容宽高，因为字体选择、换行和是否省略整段名称
   * 都只由这些输入决定。滚动改变的是块在屏幕上的绝对位置，不改变内容宽高，因此可以直接复用相对坐标； 不允许用绝对坐标做键，否则每滚动 1px 都会整批失效，失去几百个公司时的优化意义。
   */
  private static final class TileTextCacheV1 {
    private UiTheme theme;
    private String displayName;
    private String displayReturn;
    private float contentWidth = Float.NaN;
    private float contentHeight = Float.NaN;
    private TileTextPlacementV1[] placements = new TileTextPlacementV1[0];

    private boolean matches(
        UiRenderContext context,
        String nextName,
        String nextReturn,
        float nextWidth,
        float nextHeight) {
      return theme == context.theme()
          && Float.floatToIntBits(contentWidth) == Float.floatToIntBits(nextWidth)
          && Float.floatToIntBits(contentHeight) == Float.floatToIntBits(nextHeight)
          && sameText(displayName, nextName)
          && sameText(displayReturn, nextReturn);
    }

    private void rebuild(
        UiRenderContext context, String nextName, String nextReturn, float width, float height) {
      theme = context.theme();
      displayName = nextName;
      displayReturn = nextReturn;
      contentWidth = width;
      contentHeight = height;
      List<TileTextPlacementV1> created = new ArrayList<TileTextPlacementV1>(5);
      if (width >= 184f && height >= 58f) {
        float returnWidth = Math.min(112f, width * 0.36f);
        float nameWidth = Math.max(20f, width - returnWidth - 10f);
        if (fits(context, nextName, UI_FONT, nameWidth)
            && fits(context, nextReturn, UI_FONT, returnWidth)) {
          float rowHeight = Math.min(28f, height);
          float rowY = Math.max(0f, (height - 28f) * 0.5f);
          created.add(
              new TileTextPlacementV1(
                  nextName, 0f, rowY, nameWidth, rowHeight, UI_FONT, false, UiTextAlignment.LEFT));
          created.add(
              new TileTextPlacementV1(
                  nextReturn,
                  width - returnWidth,
                  rowY,
                  returnWidth,
                  rowHeight,
                  UI_FONT,
                  true,
                  UiTextAlignment.RIGHT));
          placements = created.toArray(new TileTextPlacementV1[0]);
          return;
        }
      }
      String font = width < 190f || height < 72f ? COMPACT_FONT : UI_FONT;
      float lineHeight = Math.max(12f, context.lineHeight(font));
      String returnText = fits(context, nextReturn, font, width - 4f) ? nextReturn : "";
      float returnHeight = returnText.isEmpty() ? 0f : lineHeight;
      float nameHeight = height - returnHeight - (returnText.isEmpty() ? 0f : 2f);
      int maxLines = Math.min(4, (int) Math.floor(Math.max(0f, nameHeight) / lineHeight));
      List<String> nameLines =
          maxLines > 0
              ? wrapComplete(context, nextName, font, width - 4f, maxLines)
              : Collections.<String>emptyList();
      if (nameLines.isEmpty() && returnText.isEmpty()) {
        placements = new TileTextPlacementV1[0];
        return;
      }
      float gap = nameLines.isEmpty() || returnText.isEmpty() ? 0f : 2f;
      float totalHeight = nameLines.size() * lineHeight + gap + returnHeight;
      float cursorY = Math.max(0f, (height - totalHeight) * 0.5f);
      for (String line : nameLines) {
        created.add(
            new TileTextPlacementV1(
                line, 0f, cursorY, width, lineHeight, font, false, UiTextAlignment.CENTER));
        cursorY += lineHeight;
      }
      if (!returnText.isEmpty()) {
        cursorY += gap;
        created.add(
            new TileTextPlacementV1(
                returnText, 0f, cursorY, width, lineHeight, font, true, UiTextAlignment.CENTER));
      }
      placements = created.toArray(new TileTextPlacementV1[0]);
    }

    private static boolean sameText(String left, String right) {
      return Objects.equals(left, right);
    }
  }

  /** 单行或换行后的一段文本；坐标相对热力块内容框左上角，可由滚动统一平移。 */
  private static final class TileTextPlacementV1 {
    private final String text;
    private final float offsetX;
    private final float offsetY;
    private final float width;
    private final float height;
    private final String font;
    private final boolean valueText;
    private final UiTextAlignment alignment;

    private TileTextPlacementV1(
        String text,
        float offsetX,
        float offsetY,
        float width,
        float height,
        String font,
        boolean valueText,
        UiTextAlignment alignment) {
      this.text = text;
      this.offsetX = offsetX;
      this.offsetY = offsetY;
      this.width = width;
      this.height = height;
      this.font = font;
      this.valueText = valueText;
      this.alignment = alignment;
    }
  }

  private static boolean containsLatinLetter(String text) {
    for (int index = 0; index < text.length(); ) {
      int codePoint = text.codePointAt(index);
      if (Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.LATIN
          && Character.isLetter(codePoint)) {
        return true;
      }
      index += Character.charCount(codePoint);
    }
    return false;
  }

  private static boolean containsHan(String text) {
    for (int index = 0; index < text.length(); ) {
      int codePoint = text.codePointAt(index);
      if (Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.HAN) {
        return true;
      }
      index += Character.charCount(codePoint);
    }
    return false;
  }

  private static List<MarketScreenerContentV1.HeatmapTileV1> copyTiles(
      List<MarketScreenerContentV1.HeatmapTileV1> source) {
    if (source == null) {
      throw new IllegalArgumentException("heatmap tiles must not be null");
    }
    List<MarketScreenerContentV1.HeatmapTileV1> copied =
        new ArrayList<MarketScreenerContentV1.HeatmapTileV1>(source.size());
    for (MarketScreenerContentV1.HeatmapTileV1 tile : source) {
      copied.add(Objects.requireNonNull(tile, "heatmap tile"));
    }
    return Collections.unmodifiableList(copied);
  }

  /**
   * 判断两份 tile 列表是否会产生相同树图几何。
   *
   * <p>布局只看有序身份与权重；名称、收益、颜色和选中态均可在不移动矩形的前提下原地替换。
   */
  private static boolean sameGeometry(
      List<MarketScreenerContentV1.HeatmapTileV1> current,
      List<MarketScreenerContentV1.HeatmapTileV1> next) {
    if (current.size() != next.size()) {
      return false;
    }
    for (int index = 0; index < current.size(); index++) {
      MarketScreenerContentV1.HeatmapTileV1 left = current.get(index);
      MarketScreenerContentV1.HeatmapTileV1 right = next.get(index);
      if (!left.sectorId().equals(right.sectorId())
          || Double.compare(left.weight(), right.weight()) != 0) {
        return false;
      }
    }
    return true;
  }

  private static int initialFocusIndex(List<MarketScreenerContentV1.HeatmapTileV1> values) {
    for (int index = 0; index < values.size(); index++) {
      if (values.get(index).selected()) {
        return index;
      }
    }
    return values.isEmpty() ? -1 : 0;
  }

  private static void squarify(
      List<TreemapItem> items,
      float x0,
      float y0,
      float x1,
      float y1,
      double remainingWeight,
      List<UiRect> output) {
    int start = 0;
    while (start < items.size() && remainingWeight > 0d) {
      float width = x1 - x0;
      float height = y1 - y0;
      if (width <= 0.01f || height <= 0.01f) {
        return;
      }
      int end = start + 1;
      double rowWeight = items.get(start).weight;
      double minimum = rowWeight;
      double maximum = rowWeight;
      double alpha = Math.max(height / width, width / height) / (remainingWeight * SQUARIFY_RATIO);
      double beta = rowWeight * rowWeight * alpha;
      double bestRatio = Math.max(maximum / beta, beta / minimum);
      while (end < items.size()) {
        double nextWeight = items.get(end).weight;
        double nextSum = rowWeight + nextWeight;
        double nextMinimum = Math.min(minimum, nextWeight);
        double nextMaximum = Math.max(maximum, nextWeight);
        double nextBeta = nextSum * nextSum * alpha;
        double nextRatio = Math.max(nextMaximum / nextBeta, nextBeta / nextMinimum);
        if (nextRatio > bestRatio) {
          break;
        }
        rowWeight = nextSum;
        minimum = nextMinimum;
        maximum = nextMaximum;
        bestRatio = nextRatio;
        end++;
      }
      if (width < height) {
        double rowHeight = height * rowWeight / remainingWeight;
        float cursorX = x0;
        for (int index = start; index < end; index++) {
          TreemapItem item = items.get(index);
          float tileWidth = (float) (width * item.weight / rowWeight);
          output.set(item.tileIndex, UiRect.of(cursorX, y0, tileWidth, (float) rowHeight));
          cursorX += tileWidth;
        }
        y0 += (float) rowHeight;
      } else {
        double rowWidth = width * rowWeight / remainingWeight;
        float cursorY = y0;
        for (int index = start; index < end; index++) {
          TreemapItem item = items.get(index);
          float tileHeight = (float) (height * item.weight / rowWeight);
          output.set(item.tileIndex, UiRect.of(x0, cursorY, (float) rowWidth, tileHeight));
          cursorY += tileHeight;
        }
        x0 += (float) rowWidth;
      }
      remainingWeight -= rowWeight;
      start = end;
    }
  }

  private static UiRect insetTreemapRect(UiRect rect) {
    if (rect == null || !rect.isPositive()) {
      return UiRect.EMPTY;
    }
    float inset = Math.min(2f, Math.min(rect.width(), rect.height()) * 0.12f);
    return UiRect.of(
        rect.x() + inset,
        rect.y() + inset,
        Math.max(0f, rect.width() - inset * 2f),
        Math.max(0f, rect.height() - inset * 2f));
  }

  /** 平移有效矩形；空矩形保持哨兵值，避免 scroll 平移把未布局节点变成可命中的正尺寸区域。 */
  private static UiRect translateRect(UiRect rect, float deltaX, float deltaY) {
    if (rect == null || !rect.isPositive()) {
      return rect == null ? UiRect.EMPTY : rect;
    }
    return UiRect.of(rect.x() + deltaX, rect.y() + deltaY, rect.width(), rect.height());
  }

  private static final class TreemapItem {
    private final int tileIndex;
    private double weight;

    private TreemapItem(int tileIndex, double weight) {
      this.tileIndex = tileIndex;
      this.weight = weight;
    }
  }
}
