/*
 * 职责：提供等宽分段页签的共享测量、层级底色、文本绘制和指针切换。
 * 输入/输出：标签、选中索引和变化监听器输出一个可复用节点。
 * 不变量：索引始终落在标签范围内；同一索引重复点击不重复通知。
 * 边界：页签只报告选择，不创建页面、不读取业务数据、不执行命令。
 * 最近修改：2026-12-15。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 由共享 retained tree 绘制的等宽页签条。 */
public final class Tabs extends UiNode {
  /** 页签选择变化监听器。 */
  @FunctionalInterface
  public interface SelectionListener {
    void selected(int index);
  }

  private final List<String> labels;
  private final UiTextStyle textStyle;
  private final int selectedTextArgb;
  private final int unselectedTextArgb;
  private final SelectionListener listener;
  private final List<UiTextLayoutV1> tabLayouts;
  private final UiSlidingSelectionV1 selectionHighlight = new UiSlidingSelectionV1();
  private int selectedIndex;
  private int hoveredIndex = -1;
  private int pendingFromIndex = -1;
  private long pendingStartNanos = Long.MIN_VALUE;

  /** 创建页签条并选中第一项。 */
  public Tabs(
      UiStyle style,
      List<String> labels,
      UiTextStyle textStyle,
      int selectedTextArgb,
      int unselectedTextArgb,
      SelectionListener listener) {
    this(style, labels, textStyle, selectedTextArgb, unselectedTextArgb, 0, listener);
  }

  /** 创建页签条并恢复指定选中索引。 */
  public Tabs(
      UiStyle style,
      List<String> labels,
      UiTextStyle textStyle,
      int selectedTextArgb,
      int unselectedTextArgb,
      int initialSelectedIndex,
      SelectionListener listener) {
    super(style);
    if (labels == null || labels.isEmpty()) {
      throw new IllegalArgumentException("Tabs requires at least one label");
    }
    List<String> copied = new ArrayList<String>(labels.size());
    for (String label : labels) {
      copied.add(Objects.requireNonNull(label, "label"));
    }
    this.labels = Collections.unmodifiableList(copied);
    this.textStyle =
        Objects.requireNonNull(textStyle, "textStyle").alignment(UiTextAlignment.CENTER);
    this.selectedTextArgb = selectedTextArgb;
    this.unselectedTextArgb = unselectedTextArgb;
    this.listener = Objects.requireNonNull(listener, "listener");
    selectedIndex = checkedIndex(initialSelectedIndex);
    tabLayouts = new ArrayList<UiTextLayoutV1>(labels.size());
    rebuildEmptyLayouts();
  }

  public int selectedIndex() {
    return selectedIndex;
  }

  public List<String> labels() {
    return labels;
  }

  /** 返回该点是否落在真实页签内容区；调用方与指针观察器共用同一命中判定。 */
  public boolean hitsTabAt(float x, float y) {
    UiBoxes.Box content = UiBoxes.contentBox(bounds(), style().padding());
    return content.isPositive() && content.contains(x, y);
  }

  /** 返回该方向键是否会实际切换到另一个页签，避免在边界或无效键上误报动作。 */
  public boolean willSelectionChangeForKey(int keyCode) {
    if (keyCode == UiInputEventV1.KEY_LEFT) {
      return selectedIndex > 0;
    }
    if (keyCode == UiInputEventV1.KEY_RIGHT) {
      return selectedIndex + 1 < labels.size();
    }
    return false;
  }

  /** 以代码方式选择页签；非法索引拒绝。 */
  public void select(int index) {
    if (index < 0 || index >= labels.size()) {
      throw new IllegalArgumentException("tab index outside label range");
    }
    if (selectedIndex == index) {
      return;
    }
    selectSilently(index);
    listener.selected(index);
  }

  /** 恢复页签但不重复触发页面重建，供同一页面的局部恢复使用。 */
  public void selectSilently(int index) {
    int checked = checkedIndex(index);
    if (selectedIndex == checked) {
      return;
    }
    selectedIndex = checked;
    invalidate(bounds());
  }

  /** 视图重建时延续上一个页签的滑动起点。 */
  public void setSelectionSlide(int previousIndex, long startNanos) {
    pendingFromIndex = previousIndex >= 0 && previousIndex < labels.size() ? previousIndex : -1;
    pendingStartNanos = startNanos;
    invalidate(bounds());
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
  }

  @Override
  public MeasureResult measure(
      MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
    int padding = style().padding();
    int textInset = textInset();
    int minimumTabWidth = 0;
    for (String label : labels) {
      minimumTabWidth =
          Math.max(
              minimumTabWidth,
              (int)
                      Math.ceil(
                          UiTextLayoutEngineV1.layout(label, textStyle, Integer.MAX_VALUE, context)
                              .width())
                  + textInset * 2);
    }
    // 页签每个 cell 还会在凹槽内再套一层实体装甲；过去这里只按 style.padding=2 计算文本区，
    // 英文 “Short” 等词在 1366×768 的实际字形宽度会被环带吃掉 2px 后触发省略号。共享布局必须
    // 使用与 paint/rebuildLayouts 相同的 textInset，并让调用方的页签条宽至少达到该自然宽度。
    int desiredWidth = UiBoxes.safeAdd(minimumTabWidth * labels.size(), padding * 2);
    int desiredHeight =
        UiBoxes.safeAdd(UiTextLayoutEngineV1.lineHeight(textStyle, context), padding * 2);
    MeasureResult resolved =
        UiSizing.resolve(style(), widthSpec, heightSpec, desiredWidth, desiredHeight);
    rebuildLayouts(Math.max(1, resolved.width() - padding * 2), context);
    return resolved;
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    UiBoxes.Box content = UiBoxes.contentBox(assignedBounds, style().padding());
    rebuildLayouts(Math.max(1, content.width()), context);
  }

  @Override
  public void paint(UiRenderContext context) {
    UiTheme theme = context.theme();
    UiBoxes.Box content = UiBoxes.contentBox(bounds(), style().padding());
    if (!content.isPositive()) {
      return;
    }
    int tabWidth = tabWidth(content.width());
    float radius = UiRoundedGlassPaintV1.controlRadius(context);
    // 下沉凹槽承载整组页签；未选中项 hover 时抬成三层压缩装甲片，不再用半透明平底
    // 冒充按钮，所有未选/悬停/选中高度共享同一切角公式。
    UiRoundedGlassPaintV1.groove(context, content.toRect(), radius);
    context.pushClip(content.toRect());
    try {
      UiRect selectedSurface = tabSurface(content, selectedIndex, tabWidth);
      if (hoveredIndex >= 0 && hoveredIndex != selectedIndex) {
        UiRect hoveredSurface = tabSurface(content, hoveredIndex, tabWidth);
        float hoverRadius = Math.max(1f, radius - 1f);
        float large = UiRoundedGlassPaintV1.armorLargeCut(hoveredSurface, hoverRadius);
        float small = UiRoundedGlassPaintV1.armorSmallCut(large);
        UiRoundedGlassPaintV1.fillArmorControl(
            context,
            hoveredSurface,
            large,
            small,
            large,
            small,
            theme.colors().surface(),
            1f,
            theme.colors().focus(),
            0.18f);
      }
      boolean animating;
      if (pendingFromIndex >= 0
          && pendingFromIndex < labels.size()
          && pendingFromIndex != selectedIndex) {
        UiRect fromSurface = tabSurface(content, pendingFromIndex, tabWidth);
        animating =
            selectionHighlight.paintTransition(
                context,
                Integer.valueOf(selectedIndex),
                fromSurface,
                selectedSurface,
                pendingStartNanos,
                Math.max(1f, radius - 1f),
                selectedFillColor(theme),
                0.96f);
        if (!animating) {
          pendingFromIndex = -1;
          pendingStartNanos = Long.MIN_VALUE;
        }
      } else {
        pendingFromIndex = -1;
        pendingStartNanos = Long.MIN_VALUE;
        animating =
            selectionHighlight.paint(
                context,
                Integer.valueOf(selectedIndex),
                selectedSurface,
                Math.max(1f, radius - 1f),
                selectedFillColor(theme),
                0.96f);
      }
      if (animating) {
        invalidate(bounds());
      }
      int x = content.x();
      int selectedFill = selectedFillColor(theme);
      int selectedTextColor =
          theme.colors().readableText(theme.colors().inkFor(selectedFill), selectedFill);
      int unselectedColor =
          theme
              .colors()
              .readableText(unselectedTextArgb, UiRoundedGlassPaintV1.grooveFill(theme.colors()));
      int hoveredColor =
          theme.colors().readableText(theme.colors().text(), theme.colors().surface());
      for (int index = 0; index < labels.size(); index++) {
        int width = index + 1 == labels.size() ? content.right() - x : tabWidth;
        UiRect tabBounds = UiRect.of(x, content.y(), Math.max(0, width), content.height());
        UiTextLayoutV1 layout = tabLayouts.get(index);
        UiRect textBounds =
            UiRect.of(
                tabBounds.x() + textInset(),
                Math.max(
                    tabBounds.y(), tabBounds.y() + (tabBounds.height() - layout.height()) * 0.5f),
                Math.max(1, tabBounds.width() - textInset() * 2),
                Math.max(1, tabBounds.height()));
        // 每个 cell 单独裁剪；字体或本地化增长不能把页签文字画入相邻动作区。
        context.pushClip(textBounds);
        try {
          int textY = Math.round(textBounds.y());
          int textColor =
              index == selectedIndex
                  ? selectedTextColor
                  : index == hoveredIndex ? hoveredColor : unselectedColor;
          for (String line : layout.lines()) {
            context.drawText(
                line,
                UiRect.of(textBounds.x(), textY, textBounds.width(), layout.lineHeight()),
                textStyle.fontKey(),
                textColor,
                1f,
                textStyle.alignment());
            textY += layout.lineStep();
          }
        } finally {
          context.popClip();
        }
        x += width;
      }
    } finally {
      context.popClip();
    }
  }

  private UiRect tabSurface(UiBoxes.Box content, int index, int tabWidth) {
    int clamped = Math.max(0, Math.min(labels.size() - 1, index));
    int left = content.x() + clamped * tabWidth;
    int width =
        clamped + 1 == labels.size()
            ? content.right() - left
            : Math.max(0, Math.min(tabWidth, content.right() - left));
    return UiRect.of(
        left + 2f, content.y() + 2f, Math.max(1f, width - 4f), Math.max(1f, content.height() - 4f));
  }

  /** 选中页签的实心填充色：语义色选中保留语义，其余统一使用蓝色强调。 */
  private int selectedFillColor(UiTheme theme) {
    UiTheme.Colors colors = theme.colors();
    if (selectedTextArgb == colors.positive()) {
      return colors.positive();
    }
    if (selectedTextArgb == colors.negative()) {
      return colors.negative();
    }
    if (selectedTextArgb == colors.warning()) {
      return colors.warning();
    }
    return colors.primaryAction();
  }

  @Override
  public boolean handleInput(UiInputEventV1 event) {
    if (event.kind() == UiInputEventV1.Kind.KEY_DOWN) {
      if (event.keyCode() == UiInputEventV1.KEY_LEFT) {
        select(Math.max(0, selectedIndex - 1));
        return true;
      }
      if (event.keyCode() == UiInputEventV1.KEY_RIGHT) {
        select(Math.min(labels.size() - 1, selectedIndex + 1));
        return true;
      }
      if (event.keyCode() == UiInputEventV1.KEY_ENTER
          || event.keyCode() == UiInputEventV1.KEY_SPACE) {
        return true;
      }
    }
    if (!bounds().contains(event.x(), event.y())) {
      if (event.kind() == UiInputEventV1.Kind.POINTER_MOVE) {
        setHoveredIndex(-1);
        return false;
      }
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_MOVE) {
      UiBoxes.Box moving = UiBoxes.contentBox(bounds(), style().padding());
      if (!moving.isPositive() || !moving.contains(event.x(), event.y())) {
        setHoveredIndex(-1);
        return false;
      }
      int movingWidth = tabWidth(moving.width());
      int movingIndex =
          Math.max(
              0,
              Math.min(
                  labels.size() - 1, (int) ((event.x() - moving.x()) / Math.max(1, movingWidth))));
      setHoveredIndex(movingIndex);
      return false;
    }
    if (event.kind() != UiInputEventV1.Kind.POINTER_DOWN) {
      return false;
    }
    UiBoxes.Box content = UiBoxes.contentBox(bounds(), style().padding());
    if (!content.contains(event.x(), event.y())) {
      return false;
    }
    int width = tabWidth(content.width());
    int index =
        Math.max(
            0, Math.min(labels.size() - 1, (int) ((event.x() - content.x()) / Math.max(1, width))));
    select(index);
    return true;
  }

  @Override
  protected void onPointerExit() {
    setHoveredIndex(-1);
  }

  private void setHoveredIndex(int value) {
    if (hoveredIndex == value) {
      return;
    }
    hoveredIndex = value;
    invalidate(bounds());
  }

  private void rebuildLayouts(int availableWidth, UiTextMeasureContext context) {
    int width = Math.max(1, tabWidth(availableWidth) - textInset() * 2);
    tabLayouts.clear();
    for (String label : labels) {
      tabLayouts.add(UiTextLayoutEngineV1.layout(label, textStyle, width, context));
    }
  }

  private void rebuildEmptyLayouts() {
    for (int index = 0; index < labels.size(); index++) {
      tabLayouts.add(UiTextLayoutV1.empty());
    }
  }

  private int tabWidth(int contentWidth) {
    return Math.max(1, contentWidth / labels.size());
  }

  /**
   * 返回页签文本距离 cell 边缘的真实水平安全区。
   *
   * <p>选中与悬停页签会绘制共享装甲面，外沿加方向性倒角已占用约 3px；若仍只使用旧 style.padding=2，
   * 测量阶段会认为文字放得下，绘制阶段却被裁剪。这里至少采用紧凑装甲安全边距，使测量、布局和绘制 三处共用同一值；调用方仍需给页签条足够宽度，不能让多个等宽 cell 均分后小于自然宽度。
   */
  private int textInset() {
    return Math.max(style().padding(), UiBoxes.ARMOR_TEXT_INSET_COMPACT);
  }

  private int checkedIndex(int index) {
    if (index < 0 || index >= labels.size()) {
      throw new IllegalArgumentException("tab index outside label range");
    }
    return index;
  }

  @Override
  boolean hasTransientAnimation(long nowNanos) {
    return selectionHighlight.hasTransientAnimation(nowNanos)
        || super.hasTransientAnimation(nowNanos);
  }
}
