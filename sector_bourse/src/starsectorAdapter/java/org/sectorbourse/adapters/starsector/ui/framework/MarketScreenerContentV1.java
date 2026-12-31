/*
 * 职责：声明行情筛选页的页签、工具动作、摘要文字、真实表格、板块热度 tile 与分页规格。
 * 输入/输出：业务读模型输出已格式化文字、稳定行/tile 身份和回调，供共享 retained 视图构造节点。
 * 不变量：动作和行/tile 身份唯一；列数与行单元格一致；未知/空状态由显式文字表达。
 * 边界：不读取运行时、不格式化业务数值、不执行交易，也不拥有滚动或焦点状态。
 * 失败语义：非法页签、重复身份、列数不一致或越界强度在构造期拒绝。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 行情列表与板块热度共享的不可变内容规格。 */
public final class MarketScreenerContentV1 {
  /** 页内两个稳定视图。 */
  public enum ViewV1 {
    LIST,
    HEATMAP
  }

  /** 语义色 token。 */
  public enum ToneV1 implements UiThemedToneV1 {
    TEXT(UiSemanticToneV1.TEXT),
    MUTED(UiSemanticToneV1.MUTED),
    INFO(UiSemanticToneV1.INFO),
    POSITIVE(UiSemanticToneV1.POSITIVE),
    NEGATIVE(UiSemanticToneV1.NEGATIVE),
    WARNING(UiSemanticToneV1.WARNING),
    FOCUS(UiSemanticToneV1.ACCENT);

    private final UiSemanticToneV1 semantic;

    ToneV1(UiSemanticToneV1 semantic) {
      this.semantic = semantic;
    }

    @Override
    public UiSemanticToneV1 semanticTone() {
      return semantic;
    }
  }

  /**
   * 把列表或行业聚合的语义色收敛为热力块允许的方向色。
   *
   * <p>零涨跌、待历史和读取失败在列表或广度条里可以使用普通文本色；热力块只能使用上涨、下跌或中性色。 调用方必须在这里降级为 {@link
   * ToneV1#MUTED}，不能放宽热力块构造期的方向色校验。
   */
  public static ToneV1 heatmapTone(ToneV1 tone) {
    ToneV1 checked = Objects.requireNonNull(tone, "tone");
    return checked == ToneV1.POSITIVE || checked == ToneV1.NEGATIVE ? checked : ToneV1.MUTED;
  }

  /** 一个稳定、可禁用的工具动作。 */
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

  /** 表格列规格。 */
  public static final class ColumnV1 {
    private final String header;
    private final float weight;
    private final int minimumWidth;
    private final UiTextAlignment alignment;

    public ColumnV1(String header, float weight, int minimumWidth, UiTextAlignment alignment) {
      this.header = Objects.requireNonNull(header, "header");
      if (!Float.isFinite(weight) || weight <= 0f || minimumWidth <= 0) {
        throw new IllegalArgumentException("market column weight/width is invalid");
      }
      this.weight = weight;
      this.minimumWidth = minimumWidth;
      this.alignment = Objects.requireNonNull(alignment, "alignment");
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
  }

  /** 一行稳定身份的行情数据。 */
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

    /** 创建只对指定列内精确子串着色的表格行。 */
    public RowV1(
        String rowId,
        List<String> cells,
        ToneV1 tone,
        int highlightColumnIndex,
        String highlightText,
        int highlightColorArgb) {
      this.rowId = requireText(rowId, "row id");
      if (cells == null) {
        throw new IllegalArgumentException("row cells must not be null");
      }
      List<String> copied = new ArrayList<String>(cells.size());
      for (String cell : cells) {
        copied.add(Objects.requireNonNull(cell, "row cell"));
      }
      this.cells = Collections.unmodifiableList(copied);
      this.tone = Objects.requireNonNull(tone, "tone");
      if (highlightColumnIndex < -1 || highlightColumnIndex >= copied.size()) {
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

  /** 一个行业或公司热度 tile 规格；weight 只用于树图面积，不参与业务计算。 */
  public static final class HeatmapTileV1 {
    private final String sectorId;
    private final String name;
    private final String returnText;
    private final String breadthText;
    private final String leaderText;
    private final ToneV1 tone;
    private final float intensity;
    private final boolean selected;
    private final String leaderHighlightText;
    private final int leaderHighlightColorArgb;
    private final double weight;

    public HeatmapTileV1(
        String sectorId,
        String name,
        String returnText,
        String breadthText,
        String leaderText,
        ToneV1 tone,
        float intensity,
        boolean selected) {
      this(
          sectorId,
          name,
          returnText,
          breadthText,
          leaderText,
          tone,
          intensity,
          selected,
          "",
          0,
          1d);
    }

    /** 创建只在代表公司名子串上使用势力色的热度 tile。 */
    public HeatmapTileV1(
        String sectorId,
        String name,
        String returnText,
        String breadthText,
        String leaderText,
        ToneV1 tone,
        float intensity,
        boolean selected,
        String leaderHighlightText,
        int leaderHighlightColorArgb) {
      this(
          sectorId,
          name,
          returnText,
          breadthText,
          leaderText,
          tone,
          intensity,
          selected,
          leaderHighlightText,
          leaderHighlightColorArgb,
          1d);
    }

    /** 创建带树图面积权重的热度 tile；权重必须有限且大于零。 */
    public HeatmapTileV1(
        String sectorId,
        String name,
        String returnText,
        String breadthText,
        String leaderText,
        ToneV1 tone,
        float intensity,
        boolean selected,
        String leaderHighlightText,
        int leaderHighlightColorArgb,
        double weight) {
      this.sectorId = requireText(sectorId, "sector id");
      this.name = requireText(name, "sector name");
      this.returnText = Objects.requireNonNull(returnText, "returnText");
      this.breadthText = Objects.requireNonNull(breadthText, "breadthText");
      this.leaderText = Objects.requireNonNull(leaderText, "leaderText");
      this.tone = Objects.requireNonNull(tone, "tone");
      UiSemanticToneV1 semantic = tone.semanticTone();
      if (semantic != UiSemanticToneV1.MUTED && !semantic.isDirectional()) {
        throw new IllegalArgumentException(
            "heatmap tone must be MUTED or a directional semantic tone: " + semantic);
      }
      if (!Float.isFinite(intensity) || intensity < 0f || intensity > 1f) {
        throw new IllegalArgumentException("heatmap intensity must be in [0, 1]");
      }
      this.intensity = intensity;
      this.selected = selected;
      this.leaderHighlightText = leaderHighlightText == null ? "" : leaderHighlightText;
      this.leaderHighlightColorArgb = leaderHighlightColorArgb;
      if (!Double.isFinite(weight) || weight <= 0d) {
        throw new IllegalArgumentException("heatmap weight must be finite and positive");
      }
      this.weight = weight;
    }

    public String sectorId() {
      return sectorId;
    }

    public String name() {
      return name;
    }

    public String returnText() {
      return returnText;
    }

    public String breadthText() {
      return breadthText;
    }

    public String leaderText() {
      return leaderText;
    }

    public ToneV1 tone() {
      return tone;
    }

    public float intensity() {
      return intensity;
    }

    public boolean selected() {
      return selected;
    }

    public String leaderHighlightText() {
      return leaderHighlightText;
    }

    public int leaderHighlightColorArgb() {
      return leaderHighlightColorArgb;
    }

    public double weight() {
      return weight;
    }
  }

  /** 板块热度 tile 激活回调。 */
  @FunctionalInterface
  public interface HeatmapListener {
    void selected(String sectorId);
  }

  /** 固定在内容底部的分页规格。 */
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

  /** 构造不可变行情规格的受控 builder。 */
  public static final class BuilderV1 {
    private final String listLabel;
    private final String heatmapLabel;
    private ViewV1 selectedView = ViewV1.LIST;
    private Tabs.SelectionListener viewListener;
    private List<ActionV1> toolbarActions = Collections.emptyList();
    private String summaryLead = "";
    private String summaryDetail = "";
    private int breadthAdvancing;
    private int breadthDeclining;
    private int breadthUnchanged;
    private String listTitle = "";
    private List<ColumnV1> columns = Collections.emptyList();
    private List<RowV1> rows = Collections.emptyList();
    private String selectedRowId = "";
    private Table.SelectionListener rowListener;
    private String heatmapTitle = "";
    private List<HeatmapTileV1> heatTiles = Collections.emptyList();
    private HeatmapListener heatmapListener;
    private PagerV1 pager;
    private String emptyMessage = "";
    private String footnote = "";

    public BuilderV1(String listLabel, String heatmapLabel) {
      this.listLabel = requireText(listLabel, "list tab label");
      this.heatmapLabel = requireText(heatmapLabel, "heatmap tab label");
    }

    public BuilderV1 selectedView(ViewV1 value, Tabs.SelectionListener listener) {
      selectedView = Objects.requireNonNull(value, "selectedView");
      viewListener = listener;
      return this;
    }

    public BuilderV1 toolbar(List<ActionV1> value) {
      toolbarActions =
          value == null
              ? Collections.<ActionV1>emptyList()
              : Collections.unmodifiableList(new ArrayList<ActionV1>(value));
      return this;
    }

    public BuilderV1 summary(String lead, String detail) {
      summaryLead = lead == null ? "" : lead;
      summaryDetail = detail == null ? "" : detail;
      return this;
    }

    /**
     * 声明当前筛选结果的上涨 / 下跌 / 平盘家数，供摘要卡绘制比例广度条。
     *
     * <p>三个数只用于图形比例；文案仍由 Presenter 预先格式化，组件不拼接本地化文本。 全部为 0 表示没有可信广度数据，摘要卡不绘制该条，避免画出误导性的空比例。
     */
    public BuilderV1 breadth(int advancing, int declining, int unchanged) {
      if (advancing < 0 || declining < 0 || unchanged < 0) {
        throw new IllegalArgumentException("market breadth counts must be non-negative");
      }
      breadthAdvancing = advancing;
      breadthDeclining = declining;
      breadthUnchanged = unchanged;
      return this;
    }

    public BuilderV1 list(
        String title,
        List<ColumnV1> valueColumns,
        List<RowV1> valueRows,
        String valueSelectedRowId,
        Table.SelectionListener listener) {
      listTitle = title == null ? "" : title;
      columns =
          valueColumns == null
              ? Collections.<ColumnV1>emptyList()
              : Collections.unmodifiableList(new ArrayList<ColumnV1>(valueColumns));
      rows =
          valueRows == null
              ? Collections.<RowV1>emptyList()
              : Collections.unmodifiableList(new ArrayList<RowV1>(valueRows));
      selectedRowId = valueSelectedRowId == null ? "" : valueSelectedRowId;
      rowListener = listener;
      return this;
    }

    public BuilderV1 heatmap(String title, List<HeatmapTileV1> tiles, HeatmapListener listener) {
      heatmapTitle = title == null ? "" : title;
      heatTiles =
          tiles == null
              ? Collections.<HeatmapTileV1>emptyList()
              : Collections.unmodifiableList(new ArrayList<HeatmapTileV1>(tiles));
      heatmapListener = listener;
      return this;
    }

    public BuilderV1 pager(PagerV1 value) {
      pager = value;
      return this;
    }

    public BuilderV1 emptyMessage(String value) {
      emptyMessage = value == null ? "" : value;
      return this;
    }

    public BuilderV1 footnote(String value) {
      footnote = value == null ? "" : value;
      return this;
    }

    public MarketScreenerContentV1 build() {
      return new MarketScreenerContentV1(this);
    }
  }

  private final List<String> viewLabels;
  private final ViewV1 selectedView;
  private final Tabs.SelectionListener viewListener;
  private final List<ActionV1> toolbarActions;
  private final String summaryLead;
  private final String summaryDetail;
  private final int breadthAdvancing;
  private final int breadthDeclining;
  private final int breadthUnchanged;
  private final String listTitle;
  private final List<ColumnV1> columns;
  private final List<RowV1> rows;
  private final String selectedRowId;
  private final Table.SelectionListener rowListener;
  private final String heatmapTitle;
  private final List<HeatmapTileV1> heatTiles;
  private final HeatmapListener heatmapListener;
  private final PagerV1 pager;
  private final String emptyMessage;
  private final String footnote;

  private MarketScreenerContentV1(BuilderV1 builder) {
    viewLabels =
        Collections.unmodifiableList(
            java.util.Arrays.asList(builder.listLabel, builder.heatmapLabel));
    selectedView = Objects.requireNonNull(builder.selectedView, "selectedView");
    viewListener = builder.viewListener;
    if (viewListener == null) {
      throw new IllegalArgumentException("market view tabs require a selection listener");
    }
    List<ActionV1> copiedActions = new ArrayList<ActionV1>(builder.toolbarActions.size());
    Set<String> actionIds = new HashSet<String>();
    for (ActionV1 action : builder.toolbarActions) {
      ActionV1 checked = Objects.requireNonNull(action, "action");
      if (!actionIds.add(checked.id)) {
        throw new IllegalArgumentException("duplicate market action id: " + checked.id);
      }
      copiedActions.add(checked);
    }
    toolbarActions = Collections.unmodifiableList(copiedActions);
    summaryLead = builder.summaryLead;
    summaryDetail = builder.summaryDetail;
    breadthAdvancing = builder.breadthAdvancing;
    breadthDeclining = builder.breadthDeclining;
    breadthUnchanged = builder.breadthUnchanged;
    listTitle = builder.listTitle;
    List<ColumnV1> copiedColumns = new ArrayList<ColumnV1>(builder.columns.size());
    for (ColumnV1 column : builder.columns) {
      copiedColumns.add(Objects.requireNonNull(column, "column"));
    }
    if (selectedView == ViewV1.LIST && copiedColumns.isEmpty()) {
      throw new IllegalArgumentException("market list view requires at least one column");
    }
    columns = Collections.unmodifiableList(copiedColumns);
    List<RowV1> copiedRows = new ArrayList<RowV1>(builder.rows.size());
    Set<String> rowIds = new HashSet<String>();
    for (RowV1 row : builder.rows) {
      RowV1 checked = Objects.requireNonNull(row, "row");
      if (checked.cells.size() != columns.size()) {
        throw new IllegalArgumentException("market row cell count must equal column count");
      }
      if (!rowIds.add(checked.rowId)) {
        throw new IllegalArgumentException("duplicate market row id: " + checked.rowId);
      }
      copiedRows.add(checked);
    }
    rows = Collections.unmodifiableList(copiedRows);
    selectedRowId = builder.selectedRowId;
    rowListener = builder.rowListener;
    heatmapTitle = builder.heatmapTitle;
    List<HeatmapTileV1> copiedTiles = new ArrayList<HeatmapTileV1>(builder.heatTiles.size());
    Set<String> sectorIds = new HashSet<String>();
    for (HeatmapTileV1 tile : builder.heatTiles) {
      HeatmapTileV1 checked = Objects.requireNonNull(tile, "heat tile");
      if (!sectorIds.add(checked.sectorId)) {
        throw new IllegalArgumentException("duplicate sector heat tile id: " + checked.sectorId);
      }
      copiedTiles.add(checked);
    }
    heatTiles = Collections.unmodifiableList(copiedTiles);
    heatmapListener = builder.heatmapListener;
    if (selectedView == ViewV1.HEATMAP && !heatTiles.isEmpty() && heatmapListener == null) {
      throw new IllegalArgumentException("non-empty heatmap requires a selection listener");
    }
    pager = builder.pager;
    emptyMessage = builder.emptyMessage;
    footnote = builder.footnote;
  }

  public static BuilderV1 builder(String listLabel, String heatmapLabel) {
    return new BuilderV1(listLabel, heatmapLabel);
  }

  public List<String> viewLabels() {
    return Collections.unmodifiableList(new ArrayList<String>(viewLabels));
  }

  public ViewV1 selectedView() {
    return selectedView;
  }

  public Tabs.SelectionListener viewListener() {
    return viewListener;
  }

  public List<ActionV1> toolbarActions() {
    return toolbarActions;
  }

  public String summaryLead() {
    return summaryLead;
  }

  public String summaryDetail() {
    return summaryDetail;
  }

  public int breadthAdvancing() {
    return breadthAdvancing;
  }

  public int breadthDeclining() {
    return breadthDeclining;
  }

  public int breadthUnchanged() {
    return breadthUnchanged;
  }

  public String listTitle() {
    return listTitle;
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

  public Table.SelectionListener rowListener() {
    return rowListener;
  }

  public String heatmapTitle() {
    return heatmapTitle;
  }

  public List<HeatmapTileV1> heatTiles() {
    return heatTiles;
  }

  public HeatmapListener heatmapListener() {
    return heatmapListener;
  }

  public PagerV1 pager() {
    return pager;
  }

  public String emptyMessage() {
    return emptyMessage;
  }

  public String footnote() {
    return footnote;
  }

  private static String requireText(String value, String field) {
    String checked = Objects.requireNonNull(value, field).trim();
    if (checked.isEmpty() || checked.length() > 160) {
      throw new IllegalArgumentException(field + " must contain 1 to 160 characters");
    }
    return checked;
  }
}
