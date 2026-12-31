/*
 * 职责：把顶部行业涨跌项排成紧凑的多列表格，并按语义方向着色百分比。
 * 输入/输出：不可变行业项列表输出一组 retained 文本节点和无交互表格几何。
 * 不变量：每个行业项都保留一个名称和一个涨跌值；列宽由真实文本宽度选择，文本不越过单元格。
 * 边界：不读取市场快照、不格式化业务数据、不执行筛选或交易动作。
 * 失败语义：空白名称/涨跌值、非法颜色语义或空轨道在构造期拒绝。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 顶部行业涨跌行情表。 */
public final class SectorBreadthTableViewV1 extends UiContainer {
  // 逻辑字号别名最小已提升到 13px，共享视觉行盒为 16px。每个单元格使用 16px 行槽后，
  // 58px 顶栏的 50px 行业卡可容纳三行；英文长行业名因此能自动退到三列三行而不是被省略。
  private static final int LINE_HEIGHT = 16;
  private static final int TEXT_LINE_HEIGHT = LINE_HEIGHT;
  private static final int MAX_ROWS = 3;
  // 无间隙排布让三行 16px 字形带正好落入 50px 行业卡，不再为行距挤出额外高度。
  private static final int ROW_GAP = 0;
  private static final int CELL_GAP = 1;
  private static final int CELL_PADDING_X = 2;
  private static final int MINIMUM_VALUE_WIDTH = 24;

  /** 行业涨跌的语义色。 */
  public enum ToneV1 implements UiThemedToneV1 {
    TEXT(UiSemanticToneV1.TEXT),
    MUTED(UiSemanticToneV1.MUTED),
    POSITIVE(UiSemanticToneV1.POSITIVE),
    NEGATIVE(UiSemanticToneV1.NEGATIVE);

    private final UiSemanticToneV1 semantic;

    ToneV1(UiSemanticToneV1 semantic) {
      this.semantic = semantic;
    }

    @Override
    public UiSemanticToneV1 semanticTone() {
      return semantic;
    }
  }

  /** 单个行业行情单元格。 */
  public static final class EntryV1 {
    private final String name;
    private final String value;
    private final ToneV1 tone;

    public EntryV1(String name, String value, ToneV1 tone) {
      this.name = requireText(name, "name");
      this.value = requireText(value, "value");
      this.tone = Objects.requireNonNull(tone, "tone");
    }

    public String name() {
      return name;
    }

    public String value() {
      return value;
    }

    public ToneV1 tone() {
      return tone;
    }

    @Override
    public boolean equals(Object other) {
      if (this == other) {
        return true;
      }
      if (!(other instanceof EntryV1)) {
        return false;
      }
      EntryV1 checked = (EntryV1) other;
      return name.equals(checked.name) && value.equals(checked.value) && tone == checked.tone;
    }

    @Override
    public int hashCode() {
      return Objects.hash(name, value, tone);
    }
  }

  private List<EntryV1> entries = Collections.emptyList();
  private int rowCount;
  private int columnCount;

  public SectorBreadthTableViewV1(List<EntryV1> entries) {
    super(UiStyle.of());
    setEntries(entries);
  }

  List<EntryV1> entries() {
    return entries;
  }

  int rowCount() {
    return rowCount;
  }

  int columnCount() {
    return columnCount;
  }

  void setEntries(List<EntryV1> nextEntries) {
    List<EntryV1> copied = copyEntries(nextEntries);
    if (entries.equals(copied)) {
      return;
    }
    entries = copied;
    for (UiNode child : new ArrayList<UiNode>(children())) {
      removeChild(child);
    }
    UiTheme.Colors colors = UiTheme.defaults().colors();
    for (EntryV1 entry : entries) {
      addChild(
          new Text(
              UiStyle.of(),
              entry.name(),
              UiTextStyle.singleLine("default8", TEXT_LINE_HEIGHT).ellipsize(true),
              colors.text(),
              1f));
      addChild(
          new Text(
              UiStyle.of(),
              entry.value(),
              UiTextStyle.singleLine("default8bold", TEXT_LINE_HEIGHT)
                  .alignment(UiTextAlignment.RIGHT)
                  .ellipsize(false),
              toneColor(colors, entry.tone()),
              1f));
    }
    rowCount = 0;
    columnCount = 0;
    invalidateLayout();
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
  }

  @Override
  public MeasureResult measure(
      MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
    int desiredWidth = 0;
    for (EntryV1 entry : entries) {
      desiredWidth =
          Math.max(
              desiredWidth,
              Math.round(
                  textWidth(entry.name(), "default8", context)
                      + textWidth(entry.value(), "default8bold", context)
                      + CELL_PADDING_X * 2f
                      + 4f));
    }
    int desiredHeight =
        TEXT_LINE_HEIGHT + ROW_GAP * Math.max(0, Math.min(MAX_ROWS, entries.size()) - 1);
    return UiSizing.resolve(
        style(),
        widthSpec,
        heightSpec,
        Math.max(1, desiredWidth),
        Math.max(TEXT_LINE_HEIGHT, desiredHeight));
  }

  @Override
  protected void onLayout(UiRect assignedBounds) {
    onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    if (entries.isEmpty() || assignedBounds.width() < 1f || assignedBounds.height() < 1f) {
      rowCount = 0;
      columnCount = 0;
      return;
    }
    int count = entries.size();
    int maxRows =
        Math.max(
            1,
            Math.min(
                MAX_ROWS,
                Math.max(
                    1,
                    (int)
                        Math.floor(
                            (assignedBounds.height() + ROW_GAP)
                                / (float) (TEXT_LINE_HEIGHT + ROW_GAP)))));
    int maximumCellWidth = 0;
    for (EntryV1 entry : entries) {
      maximumCellWidth =
          Math.max(
              maximumCellWidth,
              Math.round(
                  textWidth(entry.name(), "default8", context)
                      + textWidth(entry.value(), "default8bold", context)
                      + 4f));
    }
    int minimumRows = count >= 5 ? Math.min(2, maxRows) : 1;
    int rows = maxRows;
    int columns = Math.max(1, (count + rows - 1) / rows);
    for (int candidateRows = minimumRows; candidateRows <= maxRows; candidateRows++) {
      int candidateColumns = Math.max(1, (count + candidateRows - 1) / candidateRows);
      float columnWidth =
          (assignedBounds.width() - CELL_GAP * (candidateColumns - 1)) / candidateColumns;
      if (columnWidth >= maximumCellWidth + CELL_PADDING_X * 2f) {
        rows = candidateRows;
        columns = candidateColumns;
        break;
      }
    }
    rowCount = rows;
    columnCount = columns;
    float rowHeight = Math.max(1f, (assignedBounds.height() - ROW_GAP * (rows - 1)) / (float) rows);
    float columnWidth =
        Math.max(1f, (assignedBounds.width() - CELL_GAP * (columns - 1)) / (float) columns);
    for (int index = 0; index < count; index++) {
      int row = index / columns;
      int column = index % columns;
      float cellX = assignedBounds.x() + column * (columnWidth + CELL_GAP);
      float cellY = assignedBounds.y() + row * (rowHeight + ROW_GAP);
      int innerWidth = Math.max(1, Math.round(columnWidth) - CELL_PADDING_X * 2);
      Text nameText = (Text) children().get(index * 2);
      Text valueText = (Text) children().get(index * 2 + 1);
      int valueWidth =
          Math.max(
              MINIMUM_VALUE_WIDTH,
              Math.min(
                  innerWidth,
                  Math.round(textWidth(valueText.text(), "default8bold", context)) + 1));
      // 0.10.0 行业条把“名称 + 涨跌幅”当成紧凑词组左对齐，而不是把涨跌幅推到单元格右缘。
      // 名称仍按真实宽度测量并受剩余空间裁剪，既保留词组节奏，也不会和下一列重叠。
      int nameWidth =
          Math.max(
              1,
              Math.min(
                  Math.max(1, innerWidth - valueWidth - 1),
                  Math.round(textWidth(nameText.text(), "default8", context)) + 1));
      int textY = Math.round(cellY + (rowHeight - TEXT_LINE_HEIGHT) * 0.5f);
      UiLayoutPass.layoutChild(
          nameText,
          UiRect.of(Math.round(cellX) + CELL_PADDING_X, textY, nameWidth, TEXT_LINE_HEIGHT),
          context);
      UiLayoutPass.layoutChild(
          valueText,
          UiRect.of(
              Math.round(cellX) + CELL_PADDING_X + nameWidth + 1,
              textY,
              valueWidth,
              TEXT_LINE_HEIGHT),
          context);
    }
  }

  @Override
  public void paint(UiRenderContext context) {
    if (!bounds().isPositive() || rowCount <= 0 || columnCount <= 0) {
      return;
    }
    context.pushClip(bounds());
    try {
      // 0.10.0 顶栏行业条用留白区分列与行，不绘制表格网格；边线留给父级圆角卡片。
      super.paint(context);
    } finally {
      context.popClip();
    }
  }

  private static List<EntryV1> copyEntries(List<EntryV1> source) {
    if (source == null || source.isEmpty()) {
      return Collections.emptyList();
    }
    List<EntryV1> copied = new ArrayList<EntryV1>(source.size());
    for (EntryV1 entry : source) {
      copied.add(Objects.requireNonNull(entry, "entry"));
    }
    return Collections.unmodifiableList(copied);
  }

  private static int toneColor(UiTheme.Colors colors, ToneV1 tone) {
    return tone.argb(colors);
  }

  private static String requireText(String value, String label) {
    String checked = Objects.requireNonNull(value, label).trim();
    if (checked.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be blank");
    }
    return checked;
  }

  private static float textWidth(String text, String fontKey, UiTextMeasureContext context) {
    float measured;
    try {
      measured = context.textWidth(text, fontKey);
    } catch (RuntimeException failure) {
      measured = Float.NaN;
    }
    return Float.isFinite(measured) && measured >= 0f
        ? measured
        : Math.max(0, text.codePointCount(0, text.length())) * 7f;
  }
}
