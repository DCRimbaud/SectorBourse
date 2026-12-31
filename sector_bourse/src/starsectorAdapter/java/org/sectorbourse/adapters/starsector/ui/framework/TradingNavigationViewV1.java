/*
 * 职责：用同一 retained 树排布一级导航、诊断入口、详情开关和行业状态槽。
 * 输入/输出：稳定 ID、本地化标签、启用/选中状态和动作输出可测量按钮与单行状态文本。
 * 不变量：ID 唯一；主按钮按真实文本首选宽度收缩但不重叠；尾部动作固定在右侧安全区。
 * 边界：不读取工作区、本地化或市场快照，不执行导航；动作由运行时注入。
 * 失败语义：空标签、重复 ID、非正视口或非法尾部动作立即拒绝。
 * 最近修改：2026-12-14。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.sectorbourse.ui.TradingWorkstationSurfaceV1;
import org.sectorbourse.ui.WorkstationButtonRowLayoutV1;

/** 工作台一级导航与右侧上下文动作的共享 retained 行。 */
public final class TradingNavigationViewV1 extends UiContainer {
  /** 状态摘要多项之间的不可见分隔符；布局阶段按真实文本宽度换行，避免在行业名内部断开。 */
  public static final char STATUS_ITEM_SEPARATOR = '\u001f';

  private static final int START_X = 12;
  private static final int VERTICAL_INSET = 2;
  private static final int MAX_BUTTON_HEIGHT = 28;
  private static final int BUTTON_GAP = 2;
  private static final int TRAILING_GAP = 6;
  private static final int MINIMUM_BUTTON_WIDTH = 44;
  private static final int STATUS_GAP = 6;
  private static final int MINIMUM_STATUS_WIDTH = 96;

  /** 一次导航事件；返回是否真正消费。 */
  @FunctionalInterface
  public interface Activation {
    void activate();
  }

  /** 单个稳定导航项。 */
  public static final class Item {
    private final String id;
    private final String label;
    private final boolean enabled;
    private final boolean selected;
    private final Activation activation;

    public Item(String id, String label, boolean enabled, boolean selected, Activation activation) {
      this.id = requireText(id, "id");
      this.label = requireText(label, "label");
      this.enabled = enabled;
      this.selected = selected;
      this.activation = Objects.requireNonNull(activation, "activation");
    }

    public String id() {
      return id;
    }

    public String label() {
      return label;
    }

    boolean enabled() {
      return enabled;
    }

    boolean selected() {
      return selected;
    }

    void activate() {
      activation.activate();
    }
  }

  private final int width;
  private final int height;
  private final List<Button> primaryButtons;
  private final Button diagnosticsButton;
  private final Button inspectorButton;
  private final Button pauseButton;
  private final Text statusText;
  private final SectorBreadthTableViewV1 sectorBreadthTable;
  private String statusValue;
  private final Map<String, Button> byId;
  private final List<Button> trailingButtons;
  private final UiSlidingSelectionV1 primarySelectionHighlight = new UiSlidingSelectionV1();
  private final boolean headerGroup;
  private int pendingFromIndex = -1;
  private long pendingStartNanos = Long.MIN_VALUE;

  /**
   * 创建 0.10.0 命令栏专用的胶囊导航组。
   *
   * <p>该模式只承担五项一级工作区入口：外框是高度贴合的共享凹槽，按钮使用固定节奏宽度， 选中滑块由父级统一绘制。它仍复用同一 Button、焦点、指针捕获与滑动高亮节点。
   */
  public TradingNavigationViewV1(int width, int height, List<Item> primaryItems) {
    this(width, height, primaryItems, null, null, null, "", null, true);
  }

  public TradingNavigationViewV1(
      int width,
      int height,
      List<Item> primaryItems,
      Item diagnosticsItem,
      Item inspectorItem,
      String status) {
    this(width, height, primaryItems, diagnosticsItem, inspectorItem, null, status, null, false);
  }

  public TradingNavigationViewV1(
      int width,
      int height,
      List<Item> primaryItems,
      Item diagnosticsItem,
      Item inspectorItem,
      List<SectorBreadthTableViewV1.EntryV1> sectorBreadthEntries) {
    this(
        width,
        height,
        primaryItems,
        diagnosticsItem,
        inspectorItem,
        null,
        "",
        sectorBreadthEntries,
        false);
  }

  /** 创建带可选暂停/继续按钮的单行导航；暂停按钮位于详情与诊断之前。 */
  public TradingNavigationViewV1(
      int width,
      int height,
      List<Item> primaryItems,
      Item diagnosticsItem,
      Item inspectorItem,
      Item pauseItem,
      String status) {
    this(
        width,
        height,
        primaryItems,
        diagnosticsItem,
        inspectorItem,
        pauseItem,
        status,
        null,
        false);
  }

  /** 创建带可选暂停/继续按钮和结构化行业行情表的单行导航。 */
  public TradingNavigationViewV1(
      int width,
      int height,
      List<Item> primaryItems,
      Item diagnosticsItem,
      Item inspectorItem,
      Item pauseItem,
      List<SectorBreadthTableViewV1.EntryV1> sectorBreadthEntries) {
    this(
        width,
        height,
        primaryItems,
        diagnosticsItem,
        inspectorItem,
        pauseItem,
        "",
        sectorBreadthEntries,
        false);
  }

  private TradingNavigationViewV1(
      int width,
      int height,
      List<Item> primaryItems,
      Item diagnosticsItem,
      Item inspectorItem,
      Item pauseItem,
      String status,
      List<SectorBreadthTableViewV1.EntryV1> sectorBreadthEntries,
      boolean headerGroup) {
    super(UiStyle.fixed(width, height));
    if (width <= 0 || height <= 0 || primaryItems == null || primaryItems.isEmpty()) {
      throw new IllegalArgumentException("navigation requires positive size and primary items");
    }
    this.width = width;
    this.height = height;
    this.headerGroup = headerGroup;
    UiProductionDataChainV1.bindField(this, "workspace.navigation");
    int buttonHeight =
        headerGroup
            ? Math.max(1, height - 8)
            : Math.max(1, Math.min(MAX_BUTTON_HEIGHT, height - VERTICAL_INSET * 2));
    UiStyle buttonStyle = UiStyle.of().height(buttonHeight).padding(4);
    List<Button> created = new ArrayList<Button>(primaryItems.size());
    Map<String, Button> createdById = new HashMap<String, Button>();
    for (Item item : primaryItems) {
      Button button = createButton(item, buttonStyle, buttonHeight, createdById, headerGroup);
      button.setSelectionFillSuppressed(true);
      created.add(button);
      addChild(button);
    }
    diagnosticsButton =
        diagnosticsItem == null
            ? null
            : createButton(diagnosticsItem, buttonStyle, buttonHeight, createdById, headerGroup);
    if (diagnosticsButton != null) {
      addChild(diagnosticsButton);
    }
    inspectorButton =
        inspectorItem == null
            ? null
            : createButton(inspectorItem, buttonStyle, buttonHeight, createdById, headerGroup);
    if (inspectorButton != null) {
      addChild(inspectorButton);
    }
    pauseButton =
        pauseItem == null
            ? null
            : createButton(pauseItem, buttonStyle, buttonHeight, createdById, headerGroup);
    if (pauseButton != null) {
      addChild(pauseButton);
    }
    List<Button> createdTrailing = new ArrayList<Button>();
    if (pauseButton != null) {
      createdTrailing.add(pauseButton);
    }
    if (inspectorButton != null) {
      createdTrailing.add(inspectorButton);
    }
    if (diagnosticsButton != null) {
      createdTrailing.add(diagnosticsButton);
    }
    trailingButtons = Collections.unmodifiableList(createdTrailing);
    primaryButtons = Collections.unmodifiableList(created);
    byId = Collections.unmodifiableMap(createdById);
    sectorBreadthTable = new SectorBreadthTableViewV1(sectorBreadthEntries);
    boolean tableMode = !sectorBreadthTable.entries().isEmpty();
    statusText =
        new Text(
            UiStyle.of(),
            tableMode || status == null ? "" : status,
            UiTextStyle.singleLine("default", Math.max(10, Math.min(12, height / 4)))
                .wrap(true, 4)
                .lineGap(0)
                .ellipsize(false),
            UiTheme.defaults().colors().info(),
            1f);
    statusValue =
        tableMode ? joinBreadthEntries(sectorBreadthTable.entries()) : status == null ? "" : status;
    addChild(statusText);
    addChild(sectorBreadthTable);
  }

  public List<Button> buttons() {
    List<Button> result = new ArrayList<Button>(primaryButtons);
    if (pauseButton != null) {
      result.add(pauseButton);
    }
    if (inspectorButton != null) {
      result.add(inspectorButton);
    }
    if (diagnosticsButton != null) {
      result.add(diagnosticsButton);
    }
    return Collections.unmodifiableList(result);
  }

  public List<Button> primaryButtons() {
    return Collections.unmodifiableList(new ArrayList<Button>(primaryButtons));
  }

  public Button button(String id) {
    Button button = byId.get(id);
    if (button == null) {
      throw new IllegalArgumentException("unknown navigation id: " + id);
    }
    return button;
  }

  public String status() {
    return statusValue;
  }

  public List<SectorBreadthTableViewV1.EntryV1> sectorBreadthEntries() {
    return sectorBreadthTable.entries();
  }

  /** 替换既有稳定 ID 的标签；用于暂停/继续等原地状态切换，不重建节点树。 */
  public void setButtonLabel(String id, String value) {
    Button button = byId.get(id);
    if (button == null) {
      throw new IllegalArgumentException("unknown navigation id: " + id);
    }
    button.setLabel(Objects.requireNonNull(value, "value"));
  }

  /** 替换行业只更新一个文本节点，不重建导航按钮。 */
  public void setStatus(String value) {
    String next = value == null ? "" : value;
    if (statusValue.equals(next) && sectorBreadthTable.entries().isEmpty()) {
      return;
    }
    statusValue = next;
    statusText.setText(next);
    sectorBreadthTable.setEntries(Collections.<SectorBreadthTableViewV1.EntryV1>emptyList());
    invalidateLayout();
  }

  /** 原地替换行业表格项，不重建导航按钮或槽位轨道。 */
  public void setSectorBreadthEntries(List<SectorBreadthTableViewV1.EntryV1> entries) {
    List<SectorBreadthTableViewV1.EntryV1> next =
        entries == null
            ? Collections.<SectorBreadthTableViewV1.EntryV1>emptyList()
            : new ArrayList<SectorBreadthTableViewV1.EntryV1>(entries);
    if (sectorBreadthTable.entries().equals(next)) {
      return;
    }
    sectorBreadthTable.setEntries(next);
    statusValue = joinBreadthEntries(sectorBreadthTable.entries());
    statusText.setText("");
    invalidateLayout();
  }

  /** 把多个状态项连接成可在布局阶段按宽度排版的单值。 */
  public static String joinStatusItems(List<String> items) {
    Objects.requireNonNull(items, "items");
    StringBuilder joined = new StringBuilder();
    for (String item : items) {
      if (item == null) {
        continue;
      }
      String checked = item.trim().replace(STATUS_ITEM_SEPARATOR, ' ');
      if (checked.isEmpty()) {
        continue;
      }
      if (joined.length() > 0) {
        joined.append(STATUS_ITEM_SEPARATOR);
      }
      joined.append(checked);
    }
    return joined.toString();
  }

  /** 在视图随工作区重建时接续上一选中项的滑动起点。 */
  public void setPrimarySelectionSlide(int previousIndex, long startNanos) {
    pendingFromIndex =
        previousIndex >= 0 && previousIndex < primaryButtons.size() ? previousIndex : -1;
    pendingStartNanos = startNanos;
    invalidate(bounds());
  }

  @Override
  public void paint(UiRenderContext context) {
    if (headerGroup) {
      float radius = Math.max(1f, bounds().height() * 0.5f);
      UiTheme.Colors colors = context.theme().colors();
      // 深色主题直接复用原版暗青分段底；浅色主题只轻微染色，保证白色主题仍然干净。
      UiRoundedGlassPaintV1.fillArmor(
          context, bounds(), UiRoundedGlassPaintV1.grooveFill(colors), 1f, radius);
      UiRoundedGlassPaintV1.fillArmor(context, bounds(), colors.border(), 0.08f, radius);
      UiRoundedGlassPaintV1.outlineArmor(
          context,
          bounds(),
          colors.isDarkMode() ? colors.focus() : colors.border(),
          colors.isDarkMode() ? 0.46f : 0.42f,
          1.15f,
          radius);
    } else {
      UiButtonGroupTrackV1.paint(context, primaryButtons, 2f);
      UiButtonGroupTrackV1.paint(context, trailingButtons, 2f);
    }
    Button selectedPrimary = selectedPrimary();
    if (selectedPrimary != null) {
      float radius =
          headerGroup
              ? Math.max(1f, groupedSurface(selectedPrimary.bounds()).height() * 0.5f)
              : Math.max(1f, UiRoundedGlassPaintV1.controlRadius(context));
      int fill = context.theme().colors().primaryAction();
      UiRect target = groupedSurface(selectedPrimary.bounds());
      boolean animating;
      if (pendingFromIndex >= 0
          && pendingFromIndex < primaryButtons.size()
          && primaryButtons.get(pendingFromIndex) != selectedPrimary) {
        UiRect from = groupedSurface(primaryButtons.get(pendingFromIndex).bounds());
        animating =
            primarySelectionHighlight.paintTransition(
                context, selectedPrimary, from, target, pendingStartNanos, radius, fill, 0.97f);
        if (!animating) {
          pendingFromIndex = -1;
          pendingStartNanos = Long.MIN_VALUE;
        }
      } else {
        pendingFromIndex = -1;
        pendingStartNanos = Long.MIN_VALUE;
        animating =
            primarySelectionHighlight.paint(context, selectedPrimary, target, radius, fill, 0.97f);
      }
      if (animating) {
        invalidate(bounds());
      }
    } else {
      primarySelectionHighlight.reset();
      pendingFromIndex = -1;
      pendingStartNanos = Long.MIN_VALUE;
    }
    if (headerGroup) {
      super.paint(context);
      return;
    }
    for (Button trailing : trailingButtons) {
      if (!trailing.isSelected() || !trailing.isEnabled() || !trailing.bounds().isPositive()) {
        continue;
      }
      UiRoundedGlassPaintV1.fillPanel(
          context,
          groupedSurface(trailing.bounds()),
          context.theme().colors().primaryAction(),
          0.94f,
          Math.max(1f, UiRoundedGlassPaintV1.controlRadius(context)));
    }
    UiRect contentBounds =
        sectorBreadthTable.entries().isEmpty() ? statusText.bounds() : sectorBreadthTable.bounds();
    if (contentBounds.isPositive()) {
      UiRect bed =
          UiRect.of(
              contentBounds.x() - 2f,
              contentBounds.y(),
              contentBounds.width() + 4f,
              contentBounds.height());
      UiRoundedGlassPaintV1.fillPanel(
          context,
          bed,
          context.theme().colors().surface(),
          TradingWorkstationSurfaceV1.HEADER_STATUS_BED,
          Math.max(4f, UiRoundedGlassPaintV1.controlRadius(context) * 0.75f));
    }
    super.paint(context);
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return UiSizing.resolve(style(), widthSpec, heightSpec, width, height);
  }

  @Override
  protected void onLayout(UiRect assignedBounds) {
    onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    int originX = Math.round(assignedBounds.x());
    int originY = Math.round(assignedBounds.y());
    int viewWidth = Math.max(1, Math.round(assignedBounds.width()));
    int viewHeight = Math.max(1, Math.round(assignedBounds.height()));
    if (headerGroup) {
      float padding = 4f;
      float gap = org.sectorbourse.ui.TradingWorkstationHeaderLayoutV1.NAVIGATION_ITEM_GAP;
      int count = primaryButtons.size();
      float available = Math.max(1f, viewWidth - padding * 2f - gap * Math.max(0, count - 1));
      float each = available / count;
      int buttonHeight = Math.max(1, viewHeight - 8);
      int buttonY = originY + 4;
      for (int index = 0; index < count; index++) {
        layoutButton(
            primaryButtons.get(index),
            originX + padding + index * (each + gap),
            each,
            buttonY,
            buttonHeight,
            context);
      }
      UiLayoutPass.layoutChild(statusText, UiRect.EMPTY, context);
      UiLayoutPass.layoutChild(sectorBreadthTable, UiRect.EMPTY, context);
      return;
    }
    int buttonHeight = Math.max(1, Math.min(MAX_BUTTON_HEIGHT, viewHeight - VERTICAL_INSET * 2));
    int buttonY = originY + Math.max(VERTICAL_INSET, (viewHeight - buttonHeight) / 2);
    float right = originX + Math.max(START_X, viewWidth - START_X);
    float trailingStart = right;
    if (diagnosticsButton != null) {
      float diagnosticsWidth = preferredWidth(diagnosticsButton, buttonHeight, context);
      trailingStart -= diagnosticsWidth;
      layoutButton(
          diagnosticsButton, trailingStart, diagnosticsWidth, buttonY, buttonHeight, context);
      trailingStart -= TRAILING_GAP;
    }
    if (inspectorButton != null) {
      float inspectorWidth = preferredWidth(inspectorButton, buttonHeight, context);
      trailingStart -= inspectorWidth;
      layoutButton(inspectorButton, trailingStart, inspectorWidth, buttonY, buttonHeight, context);
      trailingStart -= TRAILING_GAP;
    }
    if (pauseButton != null) {
      float pauseWidth = preferredWidth(pauseButton, buttonHeight, context);
      trailingStart -= pauseWidth;
      layoutButton(pauseButton, trailingStart, pauseWidth, buttonY, buttonHeight, context);
      trailingStart -= TRAILING_GAP;
    }
    float contentStart = originX + START_X;
    float availableWidth = Math.max(1f, trailingStart - contentStart);
    float[] preferred = new float[primaryButtons.size()];
    float[] minimum = new float[primaryButtons.size()];
    for (int index = 0; index < primaryButtons.size(); index++) {
      preferred[index] = preferredWidth(primaryButtons.get(index), buttonHeight, context);
      minimum[index] = Math.min(preferred[index], MINIMUM_BUTTON_WIDTH);
    }
    WorkstationButtonRowLayoutV1.LayoutV1 row =
        WorkstationButtonRowLayoutV1.fit(
            contentStart, availableWidth, BUTTON_GAP, preferred, minimum);
    for (int index = 0; index < primaryButtons.size(); index++) {
      layoutButton(
          primaryButtons.get(index),
          row.position(index),
          row.width(index),
          buttonY,
          buttonHeight,
          context);
    }
    float statusX = row.position(row.size() - 1) + row.width(row.size() - 1) + STATUS_GAP;
    float statusWidth = Math.max(0f, trailingStart - STATUS_GAP - statusX);
    int statusY = originY + VERTICAL_INSET;
    int statusHeight = Math.max(1, viewHeight - VERTICAL_INSET * 2);
    if (!sectorBreadthTable.entries().isEmpty()) {
      if (statusWidth >= 80f) {
        UiLayoutPass.layoutChild(
            sectorBreadthTable,
            UiRect.of(
                Math.round(statusX), statusY, Math.max(1, Math.round(statusWidth)), statusHeight),
            context);
      } else {
        UiLayoutPass.layoutChild(sectorBreadthTable, UiRect.EMPTY, context);
      }
      UiLayoutPass.layoutChild(statusText, UiRect.EMPTY, context);
    } else if (statusWidth >= MINIMUM_STATUS_WIDTH) {
      int statusWidthPx = Math.max(1, Math.round(statusWidth));
      int lineHeight =
          Math.max(1, UiTextLayoutEngineV1.lineHeight(statusText.textStyle(), context));
      int fittingLines =
          Math.max(
              1,
              Math.min(
                  statusText.textStyle().maxLines(),
                  Math.max(1, statusHeight / Math.max(1, lineHeight))));
      String wrapped = wrapStatusItems(statusValue, statusWidthPx, fittingLines, context);
      statusText.setText(wrapped);
      UiLayoutPass.layoutChild(
          statusText,
          UiRect.of(Math.round(statusX), statusY, statusWidthPx, statusHeight),
          context);
    } else {
      UiLayoutPass.layoutChild(statusText, UiRect.EMPTY, context);
      UiLayoutPass.layoutChild(sectorBreadthTable, UiRect.EMPTY, context);
    }
  }

  private static String joinBreadthEntries(List<SectorBreadthTableViewV1.EntryV1> entries) {
    List<String> items = new ArrayList<String>(entries.size());
    for (SectorBreadthTableViewV1.EntryV1 entry : entries) {
      items.add(entry.name() + " " + entry.value());
    }
    return joinStatusItems(items);
  }

  private Button createButton(
      Item item,
      UiStyle style,
      int buttonHeight,
      Map<String, Button> createdById,
      boolean headerGroup) {
    Button button =
        new Button(
            style,
            item.label,
            UiTextStyle.singleLine(
                    headerGroup ? "default12" : "insignia15LTaa",
                    headerGroup ? 16 : Math.max(14, Math.min(16, buttonHeight - 12)))
                .alignment(UiTextAlignment.CENTER),
            UiTheme.defaults().colors().mutedText(),
            UiTheme.defaults().colors().inkFor(UiTheme.defaults().colors().primaryAction()),
            ignored -> {
              item.activation.activate();
              return true;
            },
            false);
    button.setEnabled(item.enabled);
    button.setSelected(item.selected);
    button.setGrouped(true);
    UiProductionDataChainV1.bindControl(button, item.id());
    if (createdById.put(item.id, button) != null) {
      throw new IllegalArgumentException("duplicate navigation id: " + item.id);
    }
    return button;
  }

  private static float preferredWidth(
      Button button, int buttonHeight, UiTextMeasureContext context) {
    MeasureResult measured =
        button.measure(MeasureSpec.unspecified(), MeasureSpec.exactly(buttonHeight), context);
    return Math.max(MINIMUM_BUTTON_WIDTH, measured.width());
  }

  private static void layoutButton(
      Button button, float x, float width, int y, int buttonHeight, UiTextMeasureContext context) {
    UiLayoutPass.layoutChild(
        button, UiRect.of(Math.round(x), y, Math.max(1, Math.round(width)), buttonHeight), context);
  }

  private Button selectedPrimary() {
    for (Button button : primaryButtons) {
      if (button.isSelected() && button.isEnabled()) {
        return button;
      }
    }
    return null;
  }

  private static UiRect groupedSurface(UiRect bounds) {
    return UiRect.of(
        bounds.x() + 2f,
        bounds.y() + 2f,
        Math.max(1f, bounds.width() - 4f),
        Math.max(1f, bounds.height() - 4f));
  }

  private static String requireText(String value, String label) {
    String checked = Objects.requireNonNull(value, label).trim();
    if (checked.isEmpty() || checked.length() > 128) {
      throw new IllegalArgumentException(label + " must contain 1 to 128 characters");
    }
    return checked;
  }

  static String wrapStatusItems(
      String raw, int widthLimit, int maxLines, UiTextMeasureContext context) {
    if (raw == null || raw.indexOf(STATUS_ITEM_SEPARATOR) < 0) {
      return raw == null ? "" : raw;
    }
    String[] parts = raw.split(String.valueOf(STATUS_ITEM_SEPARATOR), -1);
    List<String> items = new ArrayList<String>(parts.length);
    for (String part : parts) {
      String checked = part.trim();
      if (!checked.isEmpty()) {
        items.add(checked);
      }
    }
    if (items.isEmpty()) {
      return "";
    }
    int lineLimit = Math.max(1, maxLines);
    List<String> lines = new ArrayList<String>(lineLimit);
    int next = 0;
    for (int lineIndex = 0; lineIndex < lineLimit && next < items.size(); lineIndex++) {
      String line = items.get(next++);
      while (next < items.size()) {
        String candidate = line + "   " + items.get(next);
        if (measure(candidate, context) <= widthLimit) {
          line = candidate;
          next++;
        } else {
          break;
        }
      }
      lines.add(line);
    }
    if (next < items.size()) {
      int remaining = items.size() - next;
      int lastIndex = lines.size() - 1;
      String last = lines.get(lastIndex);
      String suffix = "   +" + remaining;
      while (!last.isEmpty() && measure(last + suffix, context) > widthLimit) {
        int cut = last.lastIndexOf("   ");
        if (cut < 0) {
          last = "";
          remaining++;
          suffix = "+" + remaining;
          break;
        }
        last = last.substring(0, cut);
        remaining++;
        suffix = "   +" + remaining;
      }
      lines.set(lastIndex, last + suffix);
    }
    StringBuilder wrapped = new StringBuilder();
    for (int index = 0; index < lines.size(); index++) {
      if (index > 0) {
        wrapped.append('\n');
      }
      wrapped.append(lines.get(index));
    }
    return wrapped.toString();
  }

  private static float measure(String text, UiTextMeasureContext context) {
    float measured;
    try {
      measured = context.textWidth(text, "default");
    } catch (RuntimeException failure) {
      measured = Float.NaN;
    }
    return Float.isFinite(measured) && measured >= 0f
        ? measured
        : Math.max(0, text.codePointCount(0, text.length())) * 7f;
  }

  @Override
  boolean hasTransientAnimation(long nowNanos) {
    return primarySelectionHighlight.hasTransientAnimation(nowNanos)
        || super.hasTransientAnimation(nowNanos);
  }
}
