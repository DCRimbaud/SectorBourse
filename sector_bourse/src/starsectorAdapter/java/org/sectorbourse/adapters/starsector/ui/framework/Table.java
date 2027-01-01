/*
 * 职责：用真实列宽、逐格文本测量、行高、整行 hover/选中底色和语义列绘制 retained 数据表。
 * 输入/输出：列规格与行内容输出自然表格高度、单元格行和可选选中行回调。
 * 不变量：每行列数一致；列宽由共享权重布局计算；单元格不得越过自己的列矩形；可交互表格只在同一行内释放并闭合指针捕获后提交选择。
 * 边界：不排序、不格式化业务值、不补造数据、不拥有 ScrollView 或页面状态。
 * 失败语义：空列、列数不一致、非法权重和负索引在构造或更新时拒绝。
 * 最近修改：2026-12-17。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;
import org.sectorbourse.ui.WeightedTableLayoutV1;

/** 可被 ScrollView 包裹的共享文本表格。 */
public final class Table extends UiNode {
  /** 单个表格列的最小宽度、权重、标题和对齐。 */
  public static final class Column {
    private final String header;
    private final float weight;
    private final int minimumWidth;
    private final UiTextAlignment alignment;
    private final boolean semanticColor;

    public Column(String header, float weight, int minimumWidth, UiTextAlignment alignment) {
      this(header, weight, minimumWidth, alignment, false);
    }

    public Column(
        String header,
        float weight,
        int minimumWidth,
        UiTextAlignment alignment,
        boolean semanticColor) {
      this.header = Objects.requireNonNull(header, "header");
      if (!Float.isFinite(weight) || weight < 0f || minimumWidth <= 0) {
        throw new IllegalArgumentException("column weight/width is invalid");
      }
      this.weight = weight;
      this.minimumWidth = minimumWidth;
      this.alignment = Objects.requireNonNull(alignment, "alignment");
      this.semanticColor = semanticColor;
    }
  }

  /** 不可变表格行；rowId 只用于 UI 选择，不进入业务命令。 */
  public static final class Row {
    private final String rowId;
    private final List<String> cells;
    private final int colorArgb;
    private final int highlightColumnIndex;
    private final String highlightText;
    private final int highlightColorArgb;

    public Row(String rowId, List<String> cells) {
      this(rowId, cells, Integer.MIN_VALUE);
    }

    /** 创建带主题语义颜色的行；使用默认行色时保留双参数构造器。 */
    public Row(String rowId, List<String> cells, int colorArgb) {
      this(rowId, cells, colorArgb, -1, "", 0);
    }

    /** 创建可只在指定列内精确子串使用独立颜色的行。 */
    public Row(
        String rowId,
        List<String> cells,
        int colorArgb,
        int highlightColumnIndex,
        String highlightText,
        int highlightColorArgb) {
      if (rowId == null || rowId.trim().isEmpty()) {
        throw new IllegalArgumentException("rowId must not be blank");
      }
      if (cells == null) {
        throw new IllegalArgumentException("cells must not be null");
      }
      this.rowId = rowId;
      this.cells = Collections.unmodifiableList(new ArrayList<String>(cells));
      this.colorArgb = colorArgb;
      if (highlightColumnIndex < -1 || highlightColumnIndex >= this.cells.size()) {
        throw new IllegalArgumentException("highlight column index is outside row range");
      }
      this.highlightColumnIndex = highlightColumnIndex;
      this.highlightText = highlightText == null ? "" : highlightText;
      this.highlightColorArgb = highlightColorArgb;
    }

    public String rowId() {
      return rowId;
    }

    /** 返回调用方指定的主题颜色哨兵；默认行使用 Integer.MIN_VALUE。 */
    public int colorArgb() {
      return colorArgb;
    }

    /** 返回独立着色列索引；-1 表示不覆盖任何单元格。 */
    public int highlightColumnIndex() {
      return highlightColumnIndex;
    }

    /** 返回精确着色子串；空串表示整格使用独立颜色。 */
    public String highlightText() {
      return highlightText;
    }

    /** 返回单元格独立颜色；零值表示未启用。 */
    public int highlightColorArgb() {
      return highlightColorArgb;
    }
  }

  /** 行选择变化监听器。 */
  @FunctionalInterface
  public interface SelectionListener {
    void selected(Row row, int index);
  }

  private final List<Column> columns;
  private final UiTextStyle textStyle;
  private final int headerTextArgb;
  private final int rowTextArgb;
  private final int minimumRowHeight;
  private final int cellPadding;
  private final int headerHeight;
  private final SelectionListener selectionListener;
  private List<Row> rows;
  private int[] columnWidths = new int[0];
  private List<UiTextLayoutV1> headerLayouts = Collections.emptyList();
  private List<List<UiTextLayoutV1>> cellLayouts = Collections.emptyList();
  private List<Integer> rowHeights = Collections.emptyList();
  // 每次 paint 对可见行刷新并复用的颜色缓存；保留“先全部底色、再全部文字”的顺序，避免字形抗锯齿被下一行底色覆盖。
  private int[] rowTextColors = new int[0];
  private int[] rowSemanticColors = new int[0];
  private int[] rowHighlightColors = new int[0];
  private boolean[] rowVisible = new boolean[0];
  private int selectedIndex = -1;
  private int hoveredIndex = -1;
  // 指针按下只挂起起点行，必须等同一行内松开才提交选择；宿主丢失抬起时会通知取消。
  private int pressedIndex = -1;

  /** 只有存在行选择消费者时才属于交互控件；纯只读表格不要求动作绑定。 */
  public boolean isInteractive() {
    return selectionListener != null;
  }

  /** 返回该点是否命中一个可选数据行；表头、空白和越界区域不触发动作观察。 */
  public boolean selectsRowAt(float x, float y) {
    return selectionListener != null && rowIndexAt(x, y) >= 0;
  }

  /**
   * 返回当前按下挂起的行是否会在该点松开时真正触发选择。
   *
   * <p>数据链观察器必须在 pointer-up 且释放点仍落在同一行时调用；按下或拖出后取消不能提前记为一次动作，否则失败/取消的点击也会污染动作证据。
   */
  public boolean activatesRowAt(float x, float y) {
    return selectionListener != null && pressedIndex >= 0 && rowIndexAt(x, y) == pressedIndex;
  }

  /** 创建没有行的表格；仍会测量表头。 */
  public Table(
      UiStyle style,
      List<Column> columns,
      List<Row> rows,
      UiTextStyle textStyle,
      int headerTextArgb,
      int rowTextArgb,
      int minimumRowHeight,
      int cellPadding,
      int headerHeight,
      SelectionListener selectionListener) {
    super(style);
    if (columns == null || columns.isEmpty()) {
      throw new IllegalArgumentException("Table requires at least one column");
    }
    List<Column> copiedColumns = new ArrayList<Column>(columns.size());
    for (Column column : columns) {
      copiedColumns.add(Objects.requireNonNull(column, "column"));
    }
    if (textStyle == null || minimumRowHeight <= 0 || cellPadding < 0 || headerHeight <= 0) {
      throw new IllegalArgumentException("table text and size tokens are invalid");
    }
    this.columns = Collections.unmodifiableList(copiedColumns);
    this.textStyle = textStyle;
    this.headerTextArgb = headerTextArgb;
    this.rowTextArgb = rowTextArgb;
    this.minimumRowHeight = minimumRowHeight;
    this.cellPadding = cellPadding;
    this.headerHeight = headerHeight;
    this.selectionListener = selectionListener;
    setRowsInternal(rows == null ? Collections.<Row>emptyList() : rows);
  }

  public List<Row> rows() {
    return rows;
  }

  /** 替换行集合并清除已经失效的选择。 */
  public void setRows(List<Row> value) {
    setRowsInternal(value == null ? Collections.<Row>emptyList() : value);
    invalidateLayout();
  }

  public int selectedIndex() {
    return selectedIndex;
  }

  public List<Integer> rowHeights() {
    return Collections.unmodifiableList(rowHeights);
  }

  /** 按稳定行 ID 恢复选择；不存在时返回 false 且保持当前选择。 */
  public boolean selectRowId(String rowId) {
    if (rowId == null || rowId.isEmpty()) {
      return false;
    }
    for (int index = 0; index < rows.size(); index++) {
      if (rows.get(index).rowId.equals(rowId)) {
        if (selectedIndex != index) {
          selectedIndex = index;
          invalidate(bounds());
        }
        return true;
      }
    }
    return false;
  }

  /** 返回当前选择的行 ID；没有选择时返回空串。 */
  public String selectedRowId() {
    return selectedIndex < 0 || selectedIndex >= rows.size() ? "" : rows.get(selectedIndex).rowId;
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
  }

  @Override
  public MeasureResult measure(
      MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
    int padding = style().padding();
    int widthLimit = UiBoxes.contentLimit(widthSpec, padding);
    int minimumTotal = 0;
    for (Column column : columns) {
      minimumTotal = UiBoxes.safeAdd(minimumTotal, column.minimumWidth);
    }
    int measureWidth = widthLimit == Integer.MAX_VALUE ? minimumTotal : Math.max(1, widthLimit);
    layout(widthSpec, measureWidth, context);
    int desiredHeight =
        UiBoxes.safeAdd(
            headerHeight, UiBoxes.safeAdd(sum(rowHeights), UiBoxes.safeAdd(padding, padding)));
    return UiSizing.resolve(
        style(),
        widthSpec,
        heightSpec,
        UiBoxes.safeAdd(measureWidth, UiBoxes.safeAdd(padding, padding)),
        desiredHeight);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    UiBoxes.Box content = UiBoxes.contentBox(assignedBounds, style().padding());
    layout(
        MeasureSpec.exactly(Math.max(1, content.width())), Math.max(1, content.width()), context);
  }

  @Override
  public void paint(UiRenderContext context) {
    UiTheme theme = context.theme();
    UiBoxes.Box content = UiBoxes.contentBox(bounds(), style().padding());
    if (!content.isPositive() || columnWidths.length != columns.size()) {
      return;
    }
    context.pushClip(content.toRect());
    try {
      UiTheme.Colors colors = theme.colors();
      UiRect header = UiRect.of(content.x(), content.y(), content.width(), headerHeight);
      // 表头是整张表的固定视觉锚点，使用三层实体装甲边而非平涂 Rail 外加一条轮廓；
      // 表头文字色继续按 Rail 实色计算，外圈厚度不改变列宽和命中范围。
      UiRoundedGlassPaintV1.fillPanel(
          context, header, colors.rail(), 1f, 14f, colors.border(), 0.08f);
      int headerColor = colors.readableText(headerTextArgb, colors.rail());
      int rowY = content.y() + headerHeight;
      for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
        int height = rowHeights.get(rowIndex).intValue();
        UiRect rowBounds = UiRect.of(content.x(), rowY, content.width(), height);
        rowVisible[rowIndex] = false;
        if (!context.intersectsClip(rowBounds)) {
          rowY += height;
          continue;
        }
        rowVisible[rowIndex] = true;
        Row row = rows.get(rowIndex);
        boolean selectedRow = rowIndex == selectedIndex;
        boolean hoveredRow = rowIndex == hoveredIndex;
        int rowSurface =
            selectedRow
                ? colors.primaryAction()
                : hoveredRow
                    ? colors.surface()
                    : (rowIndex & 1) != 0
                        ? TradingWorkstationPaletteV1.mixRgb(
                            colors.surface(), colors.surfaceAlternate(), 0.62f)
                        : colors.surface();
        if (selectedRow) {
          // 选中行是当前交互焦点，外圈向焦点蓝靠拢；面层与 rowSurface 完全一致，
          // 使下方 rowTextColors 预计算继续准确，不需要在逐帧绘制时重复比较色。
          UiRoundedGlassPaintV1.fillPanel(
              context, rowBounds.inset(1f), rowSurface, 1f, 12f, colors.focus(), 0.62f);
        } else if (hoveredRow) {
          // 悬停只抬升面层与外圈混色，不追加第二道细线；未悬停的隔行底色继续保持
          // 单次填充，避免长表格给每行都提交三层多边形而损失滚动性能。
          UiRoundedGlassPaintV1.fillPanel(
              context, rowBounds.inset(1f), rowSurface, 1f, 10f, colors.focus(), 0.28f);
        } else if ((rowIndex & 1) != 0) {
          // 背景仍用 surfaceAlternate 以 0.62 透明度叠在父表面上；rowSurface 是合成后的文字底色，二者不能混用。
          UiRoundedGlassPaintV1.fillArmor(
              context, rowBounds.inset(2f), colors.surfaceAlternate(), 0.62f, 10f);
        }
        int selectedInk =
            selectedRow
                ? colors.readableText(colors.inkFor(colors.primaryAction()), colors.primaryAction())
                : 0;
        int rowTextColor = selectedRow ? selectedInk : colors.readableText(rowTextArgb, rowSurface);
        rowTextColors[rowIndex] = rowTextColor;
        int semanticColor =
            row.colorArgb == Integer.MIN_VALUE
                ? rowTextColor
                : selectedRow ? selectedInk : colors.readableText(row.colorArgb, rowSurface);
        rowSemanticColors[rowIndex] = semanticColor;
        rowHighlightColors[rowIndex] =
            !selectedRow && row.highlightColorArgb != 0
                ? colors.ensureContrast(row.highlightColorArgb, rowSurface, 7.0d)
                : 0;
        rowY += height;
      }

      // 保持旧列优先文字提交顺序，确保相邻列的字形抗锯齿与完整底色叠放像素不变；屏外行直接跳过。
      rowY = content.y() + headerHeight;
      int x = content.x();
      for (int columnIndex = 0; columnIndex < columns.size(); columnIndex++) {
        int width = columnWidths[columnIndex];
        paintCell(
            context,
            headerLayouts.get(columnIndex),
            UiRect.of(
                x + cellPadding, content.y(), Math.max(1, width - cellPadding * 2), headerHeight),
            columns.get(columnIndex).alignment,
            headerColor,
            "",
            0);
        for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
          int height = rowHeights.get(rowIndex).intValue();
          if (!rowVisible[rowIndex]) {
            rowY += height;
            continue;
          }
          UiRect cellBounds =
              UiRect.of(
                  x + cellPadding,
                  rowY + cellPadding,
                  Math.max(1, width - cellPadding * 2),
                  Math.max(1, height - cellPadding * 2));
          if (context.intersectsClip(cellBounds)) {
            Row row = rows.get(rowIndex);
            boolean selectedRow = rowIndex == selectedIndex;
            int color =
                row.colorArgb != Integer.MIN_VALUE && semanticColumn(columnIndex)
                    ? rowSemanticColors[rowIndex]
                    : rowTextColors[rowIndex];
            String highlightText = "";
            int highlightColor = 0;
            if (!selectedRow
                && columnIndex == row.highlightColumnIndex
                && row.highlightColorArgb != 0) {
              if (row.highlightText.isEmpty()) {
                color = rowHighlightColors[rowIndex];
              } else {
                highlightText = row.highlightText;
                highlightColor = rowHighlightColors[rowIndex];
              }
            }
            paintCell(
                context,
                cellLayouts.get(rowIndex).get(columnIndex),
                cellBounds,
                columns.get(columnIndex).alignment,
                color,
                highlightText,
                highlightColor);
          }
          rowY += height;
        }
        rowY = content.y() + headerHeight;
        x += width;
      }
    } finally {
      context.popClip();
    }
  }

  @Override
  public boolean handleInput(UiInputEventV1 event) {
    if (event.kind() == UiInputEventV1.Kind.POINTER_MOVE) {
      int nextHover = rowIndexAt(event.x(), event.y());
      if (hoveredIndex != nextHover) {
        hoveredIndex = nextHover;
        invalidate(bounds());
      }
      return false;
    }
    if (!isInteractive() || rows.isEmpty()) {
      return false;
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_DOWN) {
      int index = rowIndexAt(event.x(), event.y());
      if (index < 0) {
        return false;
      }
      // 先锁定按下起点并保持捕获；真正的 selectedIndex 与回调只在原行内的 pointer-up 提交。
      pressedIndex = index;
      hoveredIndex = index;
      invalidate(UiBoxes.contentBox(bounds(), style().padding()).toRect());
      return true;
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_UP && pressedIndex >= 0) {
      int released = rowIndexAt(event.x(), event.y());
      int pressed = pressedIndex;
      pressedIndex = -1;
      UiRect content = UiBoxes.contentBox(bounds(), style().padding()).toRect();
      invalidate(content);
      if (released != pressed || pressed >= rows.size()) {
        return true;
      }
      selectedIndex = pressed;
      invalidate(content);
      if (selectionListener != null) {
        selectionListener.selected(rows.get(pressed), pressed);
      }
      return true;
    }
    return false;
  }

  @Override
  protected void onPointerExit() {
    if (hoveredIndex == -1 && pressedIndex == -1) {
      return;
    }
    hoveredIndex = -1;
    // 捕获期间的移动不会触发这里；只有滚动平移或真实移出且未捕获时才清理，防止残留按压。
    pressedIndex = -1;
    invalidate(bounds());
  }

  @Override
  protected void onPointerCaptureCancelled() {
    if (pressedIndex < 0) {
      return;
    }
    // 宿主确认主键已抬起但释放事件丢失时，必须丢弃挂起起点，不能留下“下次松开仍提交”的幽灵选择。
    pressedIndex = -1;
    invalidate(bounds());
  }

  private int rowIndexAt(float x, float y) {
    if (bounds() == null || !bounds().contains(x, y)) {
      return -1;
    }
    UiBoxes.Box content = UiBoxes.contentBox(bounds(), style().padding());
    if (!content.contains(x, y) || y < content.y() + headerHeight) {
      return -1;
    }
    int cursor = content.y() + headerHeight;
    for (int index = 0; index < rowHeights.size(); index++) {
      cursor += rowHeights.get(index).intValue();
      if (y < cursor) {
        return index;
      }
    }
    return -1;
  }

  private boolean semanticColumn(int columnIndex) {
    return columnIndex == 0
        || columns.get(columnIndex).semanticColor
        || columnIndex + 1 == columns.size()
        || columns.get(columnIndex).alignment == UiTextAlignment.RIGHT;
  }

  private void setRowsInternal(List<Row> value) {
    List<Row> copied = new ArrayList<Row>(value.size());
    for (Row row : value) {
      Row checked = Objects.requireNonNull(row, "row");
      if (checked.cells.size() != columns.size()) {
        throw new IllegalArgumentException("table row cell count must equal column count");
      }
      copied.add(checked);
    }
    rows = Collections.unmodifiableList(copied);
    rowTextColors = new int[rows.size()];
    rowSemanticColors = new int[rows.size()];
    rowHighlightColors = new int[rows.size()];
    rowVisible = new boolean[rows.size()];
    selectedIndex = -1;
    hoveredIndex = -1;
    pressedIndex = -1;
  }

  private void layout(MeasureSpec widthSpec, int measuredWidth, UiTextMeasureContext context) {
    float[] weights = new float[columns.size()];
    float[] minimums = new float[columns.size()];
    for (int index = 0; index < columns.size(); index++) {
      weights[index] = columns.get(index).weight;
      minimums[index] = columns.get(index).minimumWidth;
    }
    WeightedTableLayoutV1.LayoutV1 allocation =
        WeightedTableLayoutV1.compute(Math.max(columns.size(), measuredWidth), weights, minimums);
    columnWidths = new int[columns.size()];
    List<UiTextLayoutV1> header = new ArrayList<UiTextLayoutV1>(columns.size());
    for (int index = 0; index < columns.size(); index++) {
      columnWidths[index] = Math.max(1, Math.round(allocation.width(index)));
      header.add(
          UiTextLayoutEngineV1.layout(
              columns.get(index).header,
              textStyle,
              Math.max(1, columnWidths[index] - cellPadding * 2),
              context));
    }
    headerLayouts = Collections.unmodifiableList(header);
    List<List<UiTextLayoutV1>> measuredRows = new ArrayList<List<UiTextLayoutV1>>(rows.size());
    List<Integer> heights = new ArrayList<Integer>(rows.size());
    for (Row row : rows) {
      List<UiTextLayoutV1> cells = new ArrayList<UiTextLayoutV1>(columns.size());
      int height = minimumRowHeight;
      for (int index = 0; index < columns.size(); index++) {
        UiTextLayoutV1 cell =
            UiTextLayoutEngineV1.layout(
                row.cells.get(index),
                textStyle,
                Math.max(1, columnWidths[index] - cellPadding * 2),
                context);
        cells.add(cell);
        height = Math.max(height, cell.height() + cellPadding * 2);
      }
      measuredRows.add(Collections.unmodifiableList(cells));
      heights.add(Integer.valueOf(height));
    }
    cellLayouts = Collections.unmodifiableList(measuredRows);
    rowHeights = Collections.unmodifiableList(heights);
  }

  private void paintCell(
      UiRenderContext context,
      UiTextLayoutV1 layout,
      UiRect bounds,
      UiTextAlignment alignment,
      int color,
      String highlightText,
      int highlightColor) {
    if (!bounds.isPositive() || !context.intersectsClip(bounds)) {
      return;
    }
    // 布局器已经按列宽截断文本；逐单元格 pushClip 会为每一格切换 GL scissor，
    // 在长账本/订单表中形成数百次无收益状态切换。
    float y = bounds.y() + Math.max(0f, (bounds.height() - layout.height()) * 0.5f);
    for (String line : layout.lines()) {
      UiHighlightedTextV1.draw(
          context,
          line,
          UiRect.of(bounds.x(), y, bounds.width(), layout.lineHeight()),
          textStyle.fontKey(),
          color,
          1f,
          alignment,
          highlightText,
          highlightColor);
      y += layout.lineStep();
    }
  }

  private static int sum(List<Integer> values) {
    long total = 0L;
    for (Integer value : values) {
      total += Math.max(0, value.intValue());
    }
    return total >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) total;
  }
}
