/*
 * 职责：声明只读交易页面的页签、工具动作、文字、指标卡条、表格、动作列表、日历和分页内容。
 * 输入/输出：业务读模型输出已格式化文字、列规格、稳定行 ID 与回调，供共享视图构造 retained 树。
 * 不变量：列数与行单元格一致；工具/列表动作 ID 唯一；行 ID 非空；分页动作非空。
 * 边界：不读取运行时、不格式化业务数值、不执行交易，也不拥有滚动或焦点状态。
 * 失败语义：非法行列、重复动作 ID 或空回调在构造期拒绝。
 * 最近修改：2026-12-15。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 运行时和 Java2D 示意共同消费的只读数据页面规格。 */
public final class ReadOnlyDataContentV1 {
  /** 冻结主题中的语义色。 */
  public enum ToneV1 implements UiThemedToneV1 {
    TEXT(UiSemanticToneV1.TEXT),
    MUTED(UiSemanticToneV1.MUTED),
    INFO(UiSemanticToneV1.INFO),
    POSITIVE(UiSemanticToneV1.POSITIVE),
    NEGATIVE(UiSemanticToneV1.NEGATIVE),
    WARNING(UiSemanticToneV1.WARNING),
    FOCUS(UiSemanticToneV1.ACCENT),
    SUCCESS(UiSemanticToneV1.SUCCESS),
    CRITICAL(UiSemanticToneV1.CRITICAL);

    private final UiSemanticToneV1 semantic;

    ToneV1(UiSemanticToneV1 semantic) {
      this.semantic = semantic;
    }

    @Override
    public UiSemanticToneV1 semanticTone() {
      return semantic;
    }
  }

  /** 正文文字层级。 */
  public enum TextRoleV1 {
    SECTION,
    BODY,
    CAPTION
  }

  /** 一个可聚焦且可禁用的共享动作。 */
  public static final class ActionV1 {
    private final String id;
    private final String label;
    private final boolean enabled;
    private final boolean selected;
    private final Runnable activation;

    public ActionV1(
        String id, String label, boolean enabled, boolean selected, Runnable activation) {
      this.id = requireText(id, "action id");
      this.label = requireText(label, "action label");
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

    public boolean enabled() {
      return enabled;
    }

    public boolean selected() {
      return selected;
    }

    public Runnable activation() {
      return activation;
    }
  }

  /** 块基类；当前只允许文字、表格和纵向动作列表。 */
  public abstract static class BlockV1 {
    private BlockV1() {}
  }

  /** 一段按真实字体测量换行的文字。 */
  public static final class TextV1 extends BlockV1 {
    private final TextRoleV1 role;
    private final ToneV1 tone;
    private final String text;
    private final int colorArgb;
    private final String highlightText;
    private final int highlightColorArgb;

    private TextV1(TextRoleV1 role, ToneV1 tone, String text) {
      this(role, tone, text, 0, "", 0);
    }

    private TextV1(
        TextRoleV1 role,
        ToneV1 tone,
        String text,
        int colorArgb,
        String highlightText,
        int highlightColorArgb) {
      this.role = Objects.requireNonNull(role, "role");
      this.tone = Objects.requireNonNull(tone, "tone");
      this.text = Objects.requireNonNull(text, "text");
      this.colorArgb = colorArgb;
      this.highlightText = highlightText == null ? "" : highlightText;
      this.highlightColorArgb = highlightColorArgb;
    }

    public TextRoleV1 role() {
      return role;
    }

    public ToneV1 tone() {
      return tone;
    }

    public String text() {
      return text;
    }

    /** 返回整段显式颜色；零值表示沿用 tone。 */
    public int colorArgb() {
      return colorArgb;
    }

    /** 返回只着色的精确子串；空串表示无子串高亮。 */
    public String highlightText() {
      return highlightText;
    }

    /** 返回子串高亮颜色；零值表示未启用。 */
    public int highlightColorArgb() {
      return highlightColorArgb;
    }
  }

  /** 单个只读指标卡：标签、已格式化数值、可选说明和语义色。 */
  public static final class MetricV1 {
    private final String label;
    private final String value;
    private final String caption;
    private final ToneV1 tone;

    public MetricV1(String label, String value, ToneV1 tone) {
      this(label, value, "", tone);
    }

    public MetricV1(String label, String value, String caption, ToneV1 tone) {
      this.label = requireText(label, "metric label");
      this.value = requireText(value, "metric value");
      this.caption = caption == null ? "" : caption.trim();
      this.tone = Objects.requireNonNull(tone, "metric tone");
    }

    public String label() {
      return label;
    }

    public String value() {
      return value;
    }

    public String caption() {
      return caption;
    }

    public ToneV1 tone() {
      return tone;
    }
  }

  /** 由共享指标条渲染的一组关键数值块；数量随内容自然换行，不做静默截断。 */
  public static final class MetricsV1 extends BlockV1 {
    private final String title;
    private final List<MetricV1> metrics;

    private MetricsV1(String title, List<MetricV1> metrics) {
      this.title = title == null ? "" : title.trim();
      if (metrics == null || metrics.isEmpty()) {
        throw new IllegalArgumentException("metrics block requires at least one metric");
      }
      List<MetricV1> copied = new ArrayList<MetricV1>(metrics.size());
      for (MetricV1 metric : metrics) {
        copied.add(Objects.requireNonNull(metric, "metric"));
      }
      this.metrics = Collections.unmodifiableList(copied);
    }

    public String title() {
      return title;
    }

    public List<MetricV1> metrics() {
      return metrics;
    }
  }

  /** 共享卡片网格块；订单卡片等对象型列表不再被迫压平成表格行。 */
  public static final class CardGridV1 extends BlockV1 {
    private final UiCardGridViewContentV1 content;

    private CardGridV1(UiCardGridViewContentV1 content) {
      this.content = Objects.requireNonNull(content, "card grid content");
    }

    public UiCardGridViewContentV1 content() {
      return content;
    }
  }

  /** 共享进度面板块；调用方负责把业务比例换算为 [0,1] 后再传入。 */
  public static final class ProgressV1 extends BlockV1 {
    private final UiProgressPanelContentV1 content;

    private ProgressV1(UiProgressPanelContentV1 content) {
      this.content = Objects.requireNonNull(content, "progress content");
    }

    public UiProgressPanelContentV1 content() {
      return content;
    }
  }

  /** 单个表格列规格。 */
  public static final class ColumnV1 {
    private final String header;
    private final float weight;
    private final int minimumWidth;
    private final UiTextAlignment alignment;
    private final boolean semanticColor;

    public ColumnV1(String header, float weight, int minimumWidth, UiTextAlignment alignment) {
      this(header, weight, minimumWidth, alignment, false);
    }

    /** 允许指定该列使用整行语义色；其余列继续使用主文字色，避免盈亏行整行染色。 */
    public ColumnV1(
        String header,
        float weight,
        int minimumWidth,
        UiTextAlignment alignment,
        boolean semanticColor) {
      this.header = Objects.requireNonNull(header, "header");
      if (!Float.isFinite(weight) || weight < 0f || minimumWidth <= 0) {
        throw new IllegalArgumentException("table column weight/width is invalid");
      }
      this.weight = weight;
      this.minimumWidth = minimumWidth;
      this.alignment = Objects.requireNonNull(alignment, "alignment");
      this.semanticColor = semanticColor;
    }

    public String header() {
      return header;
    }

    public float weight() {
      return weight;
    }

    public int minimumWidth() {
      return minimumWidth;
    }

    public UiTextAlignment alignment() {
      return alignment;
    }

    public boolean semanticColor() {
      return semanticColor;
    }
  }

  /** 一行只读数据及其稳定身份和主题颜色。 */
  public static final class RowV1 {
    private final String rowId;
    private final List<String> cells;
    private final ToneV1 tone;
    private final int highlightColumnIndex;
    private final String highlightText;
    private final int highlightColorArgb;

    public RowV1(String rowId, List<String> cells, ToneV1 tone) {
      this(rowId, cells, tone, -1, "", 0);
    }

    /** 创建可只在指定列内精确子串使用独立颜色的表格行。 */
    public RowV1(
        String rowId,
        List<String> cells,
        ToneV1 tone,
        int highlightColumnIndex,
        String highlightText,
        int highlightColorArgb) {
      this.rowId = requireText(rowId, "row id");
      if (cells == null) {
        throw new IllegalArgumentException("cells must not be null");
      }
      this.cells = Collections.unmodifiableList(new ArrayList<String>(cells));
      this.tone = Objects.requireNonNull(tone, "tone");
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

    public List<String> cells() {
      return cells;
    }

    public ToneV1 tone() {
      return tone;
    }

    public int highlightColumnIndex() {
      return highlightColumnIndex;
    }

    public String highlightText() {
      return highlightText;
    }

    public int highlightColorArgb() {
      return highlightColorArgb;
    }
  }

  /** 带可选标题、初始选中行和行选择回调的表格块。 */
  public static final class TableV1 extends BlockV1 {
    private final String title;
    private final List<ColumnV1> columns;
    private final List<RowV1> rows;
    private final String selectedRowId;
    private final Table.SelectionListener selectionListener;

    private TableV1(
        String title,
        List<ColumnV1> columns,
        List<RowV1> rows,
        String selectedRowId,
        Table.SelectionListener selectionListener) {
      this.title = title == null ? "" : title;
      if (columns == null || columns.isEmpty()) {
        throw new IllegalArgumentException("table block requires at least one column");
      }
      List<ColumnV1> copiedColumns = new ArrayList<ColumnV1>(columns.size());
      for (ColumnV1 column : columns) {
        copiedColumns.add(Objects.requireNonNull(column, "column"));
      }
      List<RowV1> copiedRows = new ArrayList<RowV1>();
      Set<String> rowIds = new HashSet<String>();
      if (rows != null) {
        for (RowV1 row : rows) {
          RowV1 checked = Objects.requireNonNull(row, "row");
          if (checked.cells.size() != copiedColumns.size()) {
            throw new IllegalArgumentException("table row cell count must equal column count");
          }
          if (!rowIds.add(checked.rowId)) {
            throw new IllegalArgumentException("duplicate table row id: " + checked.rowId);
          }
          copiedRows.add(checked);
        }
      }
      this.columns = Collections.unmodifiableList(copiedColumns);
      this.rows = Collections.unmodifiableList(copiedRows);
      this.selectedRowId = selectedRowId == null ? "" : selectedRowId;
      this.selectionListener = selectionListener;
    }

    public String title() {
      return title;
    }

    public List<ColumnV1> columns() {
      return columns;
    }

    public List<RowV1> rows() {
      return rows;
    }

    public String selectedRowId() {
      return selectedRowId;
    }

    public Table.SelectionListener selectionListener() {
      return selectionListener;
    }
  }

  /** 日历单格：显示日期与由 Rust 投影格式化的净额，不带业务计算。 */
  public static final class CalendarDayV1 {
    private final int dayOfMonth;
    private final String label;
    private final ToneV1 tone;
    private final boolean enabled;
    private final boolean selected;
    private final Runnable activation;

    public CalendarDayV1(
        int dayOfMonth,
        String label,
        ToneV1 tone,
        boolean enabled,
        boolean selected,
        Runnable activation) {
      if (dayOfMonth < 1 || dayOfMonth > 30) {
        throw new IllegalArgumentException("calendar day must be in 1..30");
      }
      this.dayOfMonth = dayOfMonth;
      this.label = Objects.requireNonNull(label, "label");
      this.tone = Objects.requireNonNull(tone, "tone");
      this.enabled = enabled;
      this.selected = selected;
      this.activation = Objects.requireNonNull(activation, "activation");
    }

    public int dayOfMonth() {
      return dayOfMonth;
    }

    public String label() {
      return label;
    }

    public ToneV1 tone() {
      return tone;
    }

    public boolean enabled() {
      return enabled;
    }

    public boolean selected() {
      return selected;
    }

    public Runnable activation() {
      return activation;
    }
  }

  /** 六列五行、固定 30 个游戏日的月历块。 */
  public static final class CalendarV1 extends BlockV1 {
    private final String title;
    private final List<CalendarDayV1> days;

    private CalendarV1(String title, List<CalendarDayV1> days) {
      this.title = title == null ? "" : title;
      if (days == null || days.size() != 30) {
        throw new IllegalArgumentException("calendar block requires exactly 30 days");
      }
      List<CalendarDayV1> copied = new ArrayList<CalendarDayV1>(30);
      for (int index = 0; index < days.size(); index++) {
        CalendarDayV1 day = Objects.requireNonNull(days.get(index), "calendar day");
        if (day.dayOfMonth() != index + 1) {
          throw new IllegalArgumentException("calendar days must be ordered 1..30");
        }
        copied.add(day);
      }
      this.days = Collections.unmodifiableList(copied);
    }

    public String title() {
      return title;
    }

    public List<CalendarDayV1> days() {
      return days;
    }
  }

  /** 纵向动作按钮块，例如活动托盘中逐单撤销。 */
  public static final class ActionListV1 extends BlockV1 {
    private final String title;
    private final List<ActionV1> actions;

    private ActionListV1(String title, List<ActionV1> actions) {
      this.title = title == null ? "" : title;
      if (actions == null || actions.isEmpty()) {
        throw new IllegalArgumentException("action list requires at least one action");
      }
      this.actions = Collections.unmodifiableList(new ArrayList<ActionV1>(actions));
    }

    public String title() {
      return title;
    }

    public List<ActionV1> actions() {
      return actions;
    }
  }

  /** 固定在内容底部的分页状态。 */
  public static final class PagerV1 {
    private final String status;
    private final String previousLabel;
    private final String nextLabel;
    private final boolean previousEnabled;
    private final boolean nextEnabled;
    private final Runnable previousAction;
    private final Runnable nextAction;

    public PagerV1(
        String status,
        String previousLabel,
        String nextLabel,
        boolean previousEnabled,
        boolean nextEnabled,
        Runnable previousAction,
        Runnable nextAction) {
      this.status = Objects.requireNonNull(status, "status");
      this.previousLabel = Objects.requireNonNull(previousLabel, "previousLabel");
      this.nextLabel = Objects.requireNonNull(nextLabel, "nextLabel");
      this.previousEnabled = previousEnabled;
      this.nextEnabled = nextEnabled;
      this.previousAction = Objects.requireNonNull(previousAction, "previousAction");
      this.nextAction = Objects.requireNonNull(nextAction, "nextAction");
    }

    public String status() {
      return status;
    }

    public String previousLabel() {
      return previousLabel;
    }

    public String nextLabel() {
      return nextLabel;
    }

    public boolean previousEnabled() {
      return previousEnabled;
    }

    public boolean nextEnabled() {
      return nextEnabled;
    }

    public Runnable previousAction() {
      return previousAction;
    }

    public Runnable nextAction() {
      return nextAction;
    }
  }

  private final List<String> tabLabels;
  private final int selectedTabIndex;
  private final Tabs.SelectionListener tabListener;
  private final List<ActionV1> toolbarActions;
  private final List<BlockV1> blocks;
  private final PagerV1 pager;

  public ReadOnlyDataContentV1(
      List<String> tabLabels,
      int selectedTabIndex,
      Tabs.SelectionListener tabListener,
      List<ActionV1> toolbarActions,
      List<BlockV1> blocks,
      PagerV1 pager) {
    List<String> copiedTabs = new ArrayList<String>();
    if (tabLabels != null) {
      for (String label : tabLabels) {
        copiedTabs.add(Objects.requireNonNull(label, "tab label"));
      }
    }
    if (copiedTabs.isEmpty()) {
      if (selectedTabIndex != 0) {
        throw new IllegalArgumentException("empty tabs require selected index zero");
      }
    } else if (selectedTabIndex < 0 || selectedTabIndex >= copiedTabs.size()) {
      throw new IllegalArgumentException("selected tab index is outside tab range");
    }
    if (copiedTabs.size() > 1 && tabListener == null) {
      throw new IllegalArgumentException("multiple tabs require a selection listener");
    }
    List<ActionV1> copiedActions = new ArrayList<ActionV1>();
    Set<String> actionIds = new HashSet<String>();
    if (toolbarActions != null) {
      for (ActionV1 action : toolbarActions) {
        ActionV1 checked = Objects.requireNonNull(action, "toolbar action");
        if (!actionIds.add(checked.id)) {
          throw new IllegalArgumentException("duplicate action id: " + checked.id);
        }
        copiedActions.add(checked);
      }
    }
    List<BlockV1> copiedBlocks = new ArrayList<BlockV1>();
    if (blocks != null) {
      for (BlockV1 block : blocks) {
        BlockV1 checked = Objects.requireNonNull(block, "block");
        if (checked instanceof ActionListV1) {
          for (ActionV1 action : ((ActionListV1) checked).actions) {
            if (!actionIds.add(action.id)) {
              throw new IllegalArgumentException("duplicate action id: " + action.id);
            }
          }
        }
        copiedBlocks.add(checked);
      }
    }
    this.tabLabels = Collections.unmodifiableList(copiedTabs);
    this.selectedTabIndex = selectedTabIndex;
    this.tabListener = tabListener;
    this.toolbarActions = Collections.unmodifiableList(copiedActions);
    this.blocks = Collections.unmodifiableList(copiedBlocks);
    this.pager = pager;
  }

  public static TextV1 text(TextRoleV1 role, ToneV1 tone, String text) {
    return new TextV1(role, tone, text);
  }

  /** 创建整段使用独立 ARGB 颜色的文字块。 */
  public static TextV1 text(TextRoleV1 role, ToneV1 tone, String text, int colorArgb) {
    return new TextV1(role, tone, text, colorArgb, "", 0);
  }

  /** 创建只在精确子串上使用独立 ARGB 颜色的文字块。 */
  public static TextV1 highlightedText(
      TextRoleV1 role, ToneV1 tone, String text, String highlightText, int highlightColorArgb) {
    return new TextV1(role, tone, text, 0, highlightText, highlightColorArgb);
  }

  /** 创建共享指标卡条块；标题为空时只渲染指标行。 */
  public static MetricsV1 metrics(String title, List<MetricV1> metrics) {
    return new MetricsV1(title, metrics);
  }

  /** 创建声明式卡片网格块。 */
  public static CardGridV1 cards(UiCardGridViewContentV1 content) {
    return new CardGridV1(content);
  }

  /** 创建声明式进度面板块。 */
  public static ProgressV1 progress(UiProgressPanelContentV1 content) {
    return new ProgressV1(content);
  }

  public static TableV1 table(
      String title,
      List<ColumnV1> columns,
      List<RowV1> rows,
      String selectedRowId,
      Table.SelectionListener selectionListener) {
    return new TableV1(title, columns, rows, selectedRowId, selectionListener);
  }

  public static ActionListV1 actionList(String title, List<ActionV1> actions) {
    return new ActionListV1(title, actions);
  }

  /** 创建固定 30 日的月历块。 */
  public static CalendarV1 calendar(String title, List<CalendarDayV1> days) {
    return new CalendarV1(title, days);
  }

  public List<String> tabLabels() {
    return tabLabels;
  }

  public int selectedTabIndex() {
    return selectedTabIndex;
  }

  public Tabs.SelectionListener tabListener() {
    return tabListener;
  }

  public List<ActionV1> toolbarActions() {
    return toolbarActions;
  }

  public List<BlockV1> blocks() {
    return blocks;
  }

  public PagerV1 pager() {
    return pager;
  }

  private static String requireText(String value, String label) {
    String checked = Objects.requireNonNull(value, label).trim();
    if (checked.isEmpty() || checked.length() > 160) {
      throw new IllegalArgumentException(label + " must contain 1 to 160 characters");
    }
    return checked;
  }
}
