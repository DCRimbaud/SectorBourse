/*
 * 职责：以真实文本、圆角 tile、行业收益强度、分页数据和指针/键盘命中绘制板块热度。
 * 输入/输出：不可变 HeatmapTileV1 列表与父级约束输出自然高度、tile 边界和行业选择回调。
 * 不变量：tile 不重叠；颜色不是唯一编码，收益/家数/代表公司始终以文本显示；越界文本被裁剪。
 * 边界：不聚合数据、不格式化业务值、不创建滚动 owner；只消费共享框架与主题 token。
 * 失败语义：空 tile 列表可测量为零行；非法命中或空回调不触发动作。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 板块收益热力图 retained 节点。 */
public final class SectorHeatmapV1 extends UiNode {
  /** 单 tile 高度，固定 4px 网格。 */
  public static final int TILE_HEIGHT = 92;

  /** tile 间距。 */
  public static final int TILE_GAP = 8;

  /** 热力图内边距。 */
  public static final int PADDING = 4;

  private static final String UI_FONT = "insignia15LTaa";
  private static final String BODY_FONT = "default";

  private final List<MarketScreenerContentV1.HeatmapTileV1> tiles;
  private final MarketScreenerContentV1.HeatmapListener listener;
  private List<UiRect> tileBounds = Collections.emptyList();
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
    if (tiles == null) {
      throw new IllegalArgumentException("heatmap tiles must not be null");
    }
    List<MarketScreenerContentV1.HeatmapTileV1> copied =
        new ArrayList<MarketScreenerContentV1.HeatmapTileV1>(tiles.size());
    int selected = -1;
    for (int index = 0; index < tiles.size(); index++) {
      MarketScreenerContentV1.HeatmapTileV1 tile =
          Objects.requireNonNull(tiles.get(index), "heatmap tile");
      copied.add(tile);
      if (tile.selected() && selected < 0) {
        selected = index;
      }
    }
    this.tiles = Collections.unmodifiableList(copied);
    this.listener = listener;
    focusIndex = selected >= 0 ? selected : (this.tiles.isEmpty() ? -1 : 0);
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
    return tileBounds.get(index);
  }

  public List<MarketScreenerContentV1.HeatmapTileV1> tiles() {
    return tiles;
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
      return;
    }
    int columns = columnsForWidth(content.width());
    float tileWidth = Math.max(1f, (content.width() - TILE_GAP * (columns - 1)) / (float) columns);
    List<UiRect> laidOut = new ArrayList<UiRect>(tiles.size());
    for (int index = 0; index < tiles.size(); index++) {
      int row = index / columns;
      int column = index % columns;
      laidOut.add(
          UiRect.of(
              content.x() + column * (tileWidth + TILE_GAP),
              content.y() + row * (TILE_HEIGHT + TILE_GAP),
              tileWidth,
              TILE_HEIGHT));
    }
    tileBounds = Collections.unmodifiableList(laidOut);
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    UiTheme.Colors colors = context.theme().colors();
    for (int index = 0; index < tileBounds.size(); index++) {
      paintTile(context, colors, index, tiles.get(index), tileBounds.get(index));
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
      moveFocus(-1);
      return true;
    }
    if (key == UiInputEventV1.KEY_RIGHT) {
      moveFocus(1);
      return true;
    }
    if (key == UiInputEventV1.KEY_UP) {
      moveFocus(-columns());
      return true;
    }
    if (key == UiInputEventV1.KEY_DOWN) {
      moveFocus(columns());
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
    int tone = tile.tone().argb();
    int accent = tile.tone() == MarketScreenerContentV1.ToneV1.MUTED ? colors.focus() : tone;
    float radius = UiRoundedGlassPaintV1.CARD_RADIUS;
    UiRoundedGlassPaintV1.fill(
        context,
        rect,
        colors.surfaceAlternate(),
        pressed ? 0.94f : emphasized ? 0.90f : hovered ? 0.84f : 0.76f,
        radius);
    if (tile.tone() != MarketScreenerContentV1.ToneV1.MUTED) {
      float tint = 0.06f + tile.intensity() * 0.20f;
      float stateBoost = pressed ? 0.07f : hovered ? 0.035f : emphasized ? 0.020f : 0f;
      UiRoundedGlassPaintV1.fill(context, rect, tone, Math.min(0.32f, tint + stateBoost), radius);
    } else if (hovered || emphasized) {
      UiRoundedGlassPaintV1.fill(context, rect, colors.rail(), 0.20f, radius);
    }
    if (pressed) {
      UiRoundedGlassPaintV1.fill(context, rect, colors.background(), 0.20f, radius);
    }
    UiRoundedGlassPaintV1.outline(
        context,
        rect,
        emphasized || hovered ? accent : colors.border(),
        emphasized ? 0.90f : hovered ? 0.56f : 0.34f,
        emphasized ? 1.8f : hovered ? 1.2f : 1f,
        radius);

    UiRect content =
        UiRect.of(
            rect.x() + 12f, rect.y() + 8f, Math.max(1f, rect.width() - 24f), rect.height() - 16f);
    context.pushClip(content);
    try {
      float returnWidth = Math.min(118f, content.width() * 0.46f);
      float nameWidth = Math.max(24f, content.width() - returnWidth - 8f);
      String name = fitLine(context, tile.name(), UI_FONT, nameWidth);
      String returnText = fitLine(context, tile.returnText(), UI_FONT, returnWidth);
      context.drawText(
          name,
          UiRect.of(content.x(), content.y(), nameWidth, 22f),
          UI_FONT,
          colors.text(),
          1f,
          UiTextAlignment.LEFT);
      context.drawText(
          returnText,
          UiRect.of(
              content.x() + content.width() - returnWidth, content.y() - 1f, returnWidth, 28f),
          UI_FONT,
          accent,
          1f,
          UiTextAlignment.RIGHT);
      String breadth = fitLine(context, tile.breadthText(), BODY_FONT, content.width());
      context.drawText(
          breadth,
          UiRect.of(content.x(), content.y() + 34f, content.width(), 16f),
          BODY_FONT,
          colors.mutedText(),
          1f,
          UiTextAlignment.LEFT);
      String leader = fitLine(context, tile.leaderText(), BODY_FONT, content.width());
      UiHighlightedTextV1.draw(
          context,
          leader,
          UiRect.of(content.x(), content.y() + 54f, content.width(), 16f),
          BODY_FONT,
          colors.text(),
          0.92f,
          UiTextAlignment.LEFT,
          tile.leaderHighlightText(),
          tile.leaderHighlightColorArgb());
    } finally {
      context.popClip();
    }
  }

  private void activate(int index) {
    if (listener != null && index >= 0 && index < tiles.size()) {
      listener.selected(tiles.get(index).sectorId());
    }
  }

  private void moveFocus(int delta) {
    if (tiles.isEmpty()) {
      return;
    }
    int next = Math.max(0, Math.min(tiles.size() - 1, Math.max(0, focusIndex) + delta));
    if (next != focusIndex) {
      focusIndex = next;
      invalidate(bounds());
    }
  }

  private int columns() {
    UiBoxes.Box content = UiBoxes.contentBox(bounds(), style().padding());
    return columnsForWidth(Math.max(1, content.width()));
  }

  private int indexAt(float x, float y) {
    for (int index = 0; index < tileBounds.size(); index++) {
      if (tileBounds.get(index).contains(x, y)) {
        return index;
      }
    }
    return -1;
  }

  private static String fitLine(
      UiRenderContext context, String text, String fontKey, float maximumWidth) {
    String safe = text == null ? "" : text;
    if (maximumWidth <= 0f || safe.isEmpty()) {
      return "";
    }
    if (context.textWidth(safe, fontKey) <= maximumWidth) {
      return safe;
    }
    String ellipsis = "...";
    float ellipsisWidth = context.textWidth(ellipsis, fontKey);
    if (ellipsisWidth >= maximumWidth) {
      return "";
    }
    int end = safe.length();
    while (end > 0) {
      end = safe.offsetByCodePoints(end, -1);
      String candidate = safe.substring(0, end) + ellipsis;
      if (context.textWidth(candidate, fontKey) <= maximumWidth) {
        return candidate;
      }
    }
    return ellipsis;
  }
}
