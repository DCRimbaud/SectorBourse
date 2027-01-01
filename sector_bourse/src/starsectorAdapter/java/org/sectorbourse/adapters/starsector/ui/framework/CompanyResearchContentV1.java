/*
 * 职责：描述公司研究页的页签、声明式正文块、表格行和可选分页动作。
 * 输入/输出：业务层提供已格式化文字、列规格和主题语义，输出不可变内容供共享视图构造。
 * 不变量：列规格与行单元格数量一致；页签索引和分页动作在构造期校验。
 * 边界：不读取工作区、市场、存档或本地化资源，不执行命令，不生成财务或新闻数据。
 * 失败语义：空页签、列数不一致、非法权重或空动作立即拒绝。
 * 最近修改：2026-12-30。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 运行时和离屏示意共同消费的公司正文声明。 */
public final class CompanyResearchContentV1 {
  /** 主题语义色；组件绘制时再解析为当前主题 ARGB。 */
  public enum ToneV1 implements UiThemedToneV1 {
    TEXT(UiSemanticToneV1.TEXT),
    MUTED(UiSemanticToneV1.MUTED),
    INFO(UiSemanticToneV1.INFO),
    POSITIVE(UiSemanticToneV1.POSITIVE),
    NEGATIVE(UiSemanticToneV1.NEGATIVE),
    WARNING(UiSemanticToneV1.WARNING),
    SUCCESS(UiSemanticToneV1.SUCCESS),
    CRITICAL(UiSemanticToneV1.CRITICAL),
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

  /** 正文文字层级。 */
  public enum TextRoleV1 {
    SECTION,
    BODY,
    CAPTION
  }

  /**
   * 新闻卡片的筛选归属。
   *
   * <p>展示分类文本由本地化模板提供；这里只保存与语言无关的稳定筛选键，避免中文“公司行动”和 英文 “Corporate” 因显示文案变化而失去筛选一致性。
   */
  public enum NewsCategoryV1 {
    ALL("all"),
    OPERATIONS("operations"),
    RISK("risk"),
    CORPORATE("corporate");

    private final String id;

    NewsCategoryV1(String id) {
      this.id = id;
    }

    public String id() {
      return id;
    }
  }

  /** 正文块基类；包含文字、表格、仪表盘、分栏明细、信号和新闻等不可变内容。 */
  public abstract static class BlockV1 {
    private BlockV1() {}
  }

  /** 一段按共享字体测量规则换行的文字。 */
  public static final class TextBlockV1 extends BlockV1 {
    private final TextRoleV1 role;
    private final ToneV1 tone;
    private final String text;
    private final List<UiTextHighlightV1> highlights;

    private TextBlockV1(
        TextRoleV1 role, ToneV1 tone, String text, List<UiTextHighlightV1> highlights) {
      this.role = Objects.requireNonNull(role, "role");
      this.tone = Objects.requireNonNull(tone, "tone");
      this.text = Objects.requireNonNull(text, "text");
      List<UiTextHighlightV1> copied = new ArrayList<UiTextHighlightV1>();
      if (highlights != null) {
        for (UiTextHighlightV1 highlight : highlights) {
          copied.add(Objects.requireNonNull(highlight, "highlight"));
        }
      }
      this.highlights = Collections.unmodifiableList(copied);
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

    public List<UiTextHighlightV1> highlights() {
      return highlights;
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

  /** 一行已格式化表格文字。 */
  public static final class RowV1 {
    private final String rowId;
    private final List<String> cells;
    private final ToneV1 tone;

    public RowV1(String rowId, List<String> cells, ToneV1 tone) {
      String checkedId = Objects.requireNonNull(rowId, "rowId").trim();
      if (checkedId.isEmpty()) {
        throw new IllegalArgumentException("rowId must not be blank");
      }
      if (cells == null) {
        throw new IllegalArgumentException("cells must not be null");
      }
      this.rowId = checkedId;
      this.cells = Collections.unmodifiableList(new ArrayList<String>(cells));
      this.tone = Objects.requireNonNull(tone, "tone");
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
  }

  /** 表格块及可选标题。 */
  public static final class TableBlockV1 extends BlockV1 {
    private final String title;
    private final List<ColumnV1> columns;
    private final List<RowV1> rows;

    private TableBlockV1(String title, List<ColumnV1> columns, List<RowV1> rows) {
      this.title = title == null ? "" : title;
      if (columns == null || columns.isEmpty()) {
        throw new IllegalArgumentException("table block requires at least one column");
      }
      List<ColumnV1> copiedColumns = new ArrayList<ColumnV1>(columns.size());
      for (ColumnV1 column : columns) {
        copiedColumns.add(Objects.requireNonNull(column, "column"));
      }
      List<RowV1> copiedRows = new ArrayList<RowV1>();
      if (rows != null) {
        for (RowV1 row : rows) {
          RowV1 checked = Objects.requireNonNull(row, "row");
          if (checked.cells.size() != copiedColumns.size()) {
            throw new IllegalArgumentException("table row cell count must equal column count");
          }
          copiedRows.add(checked);
        }
      }
      this.columns = Collections.unmodifiableList(copiedColumns);
      this.rows = Collections.unmodifiableList(copiedRows);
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
  }

  /** 一段按真实模型权重绘制的多空 PK 条；颜色由当前主题的涨跌配色约定解析。 */
  public static final class SignalBalanceBlockV1 extends BlockV1 {
    private final SignalBalanceContentV1 content;

    private SignalBalanceBlockV1(SignalBalanceContentV1 content) {
      this.content = Objects.requireNonNull(content, "content");
    }

    public SignalBalanceContentV1 content() {
      return content;
    }
  }

  /** 公司页单个只读指标卡；颜色在绘制时按活动主题解析。 */
  public static final class MetricV1 {
    private final String label;
    private final String value;
    private final String caption;
    private final ToneV1 tone;
    private final float[] sparkline;

    public MetricV1(String label, String value, String caption, ToneV1 tone) {
      this(label, value, caption, tone, new float[0]);
    }

    /**
     * 创建带真实走势小图的指标卡。
     *
     * <p>sparkline 是业务层按真实历史序列取样的原始数值；没有真实序列时传空数组，视图不会 自造折线。数组在构造期复制并校验为 2..256 个有限数，允许承载一个季度以上的日线，
     * 同时避免调用方后续修改展示数据。
     */
    public MetricV1(String label, String value, String caption, ToneV1 tone, float... sparkline) {
      this.label = requireText(label, "metric label");
      this.value = requireText(value, "metric value");
      this.caption = caption == null ? "" : caption.trim();
      this.tone = Objects.requireNonNull(tone, "metric tone");
      this.sparkline = copySparkline(sparkline, "metric sparkline");
    }

    public MetricV1(String label, String value, ToneV1 tone) {
      this(label, value, "", tone);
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

    /** 返回真实历史走势副本；空数组表示该指标没有可展示的时间序列。 */
    public float[] sparkline() {
      return sparkline.length == 0 ? new float[0] : sparkline.clone();
    }
  }

  /**
   * 校验并复制指标走势序列，供公司内容模型和共享指标条共同使用。
   *
   * <p>只有 2 个以上有限点才进入内容模型；最多 256 点控制每张卡的原始点数上限，避免业务 层把数千个原始样本塞进每帧重绘的 retained 节点。实际绘制门槛由共享指标条按时间桶聚合
   * 后判断，内容层不自行补点。
   */
  static float[] copySparkline(float[] source, String label) {
    if (source == null || source.length == 0) {
      return new float[0];
    }
    if (source.length < 2 || source.length > 256) {
      throw new IllegalArgumentException(label + " must contain 2 to 256 points");
    }
    float[] copy = new float[source.length];
    for (int index = 0; index < source.length; index++) {
      float value = source[index];
      if (!Float.isFinite(value)) {
        throw new IllegalArgumentException(label + " contains a non-finite value");
      }
      copy[index] = value;
    }
    return copy;
  }

  /** 公司页顶部指标条；与订单、账户页共用同一个 MetricStripViewV1 视觉组件。 */
  public static final class MetricsBlockV1 extends BlockV1 {
    private final String title;
    private final List<MetricV1> metrics;

    private MetricsBlockV1(String title, List<MetricV1> metrics) {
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

  /** 带比例与语义色的单行进度要素，用于信号驱动、覆盖来源和分栏主指标。 */
  public static final class ProgressItemV1 {
    private final String label;
    private final String value;
    private final float progress;
    private final ToneV1 tone;

    public ProgressItemV1(String label, String value, float progress, ToneV1 tone) {
      this.label = requireText(label, "progress item label");
      this.value = optionalText(value);
      if (!Float.isFinite(progress) || progress < 0f || progress > 1f) {
        throw new IllegalArgumentException("progress item progress must be finite and in [0,1]");
      }
      this.progress = progress;
      this.tone = Objects.requireNonNull(tone, "progress item tone");
    }

    public String label() {
      return label;
    }

    public String value() {
      return value;
    }

    public float progress() {
      return progress;
    }

    public ToneV1 tone() {
      return tone;
    }
  }

  /** 一张小型统计卡，只显示标签与主值。 */
  public static final class StatV1 {
    private final String label;
    private final String value;
    private final ToneV1 tone;

    public StatV1(String label, String value) {
      this(label, value, ToneV1.TEXT);
    }

    public StatV1(String label, String value, ToneV1 tone) {
      this.label = requireText(label, "stat label");
      this.value = requireText(value, "stat value");
      this.tone = Objects.requireNonNull(tone, "stat tone");
    }

    public String label() {
      return label;
    }

    public String value() {
      return value;
    }

    public ToneV1 tone() {
      return tone;
    }
  }

  /** 三列明细行：左侧名称、中间证据、右侧读数。 */
  public static final class DetailRowV1 {
    private final String label;
    private final String value;
    private final String trailing;
    private final ToneV1 tone;

    public DetailRowV1(String label, String value, String trailing, ToneV1 tone) {
      this.label = requireText(label, "detail label");
      this.value = optionalText(value);
      this.trailing = optionalText(trailing);
      this.tone = Objects.requireNonNull(tone, "detail tone");
    }

    public String label() {
      return label;
    }

    public String value() {
      return value;
    }

    public String trailing() {
      return trailing;
    }

    public ToneV1 tone() {
      return tone;
    }
  }

  /** 摘要卡中的左标签、右数值二元组。 */
  public static final class KeyValueV1 {
    private final String label;
    private final String value;
    private final ToneV1 tone;

    public KeyValueV1(String label, String value) {
      this(label, value, ToneV1.TEXT);
    }

    public KeyValueV1(String label, String value, ToneV1 tone) {
      this.label = requireText(label, "key value label");
      this.value = requireText(value, "key value value");
      this.tone = Objects.requireNonNull(tone, "key value tone");
    }

    public String label() {
      return label;
    }

    public String value() {
      return value;
    }

    public ToneV1 tone() {
      return tone;
    }
  }

  /** 信号面板中的单行季度快照；金额与环比均为已格式化文本，不参与视觉归一化。 */
  public static final class QuarterRowV1 {
    private final String period;
    private final String result;
    private final String change;
    private final ToneV1 tone;

    public QuarterRowV1(String period, String result, String change, ToneV1 tone) {
      this.period = requireText(period, "quarter period");
      this.result = requireText(result, "quarter result");
      this.change = optionalText(change);
      this.tone = Objects.requireNonNull(tone, "quarter tone");
    }

    public String period() {
      return period;
    }

    public String result() {
      return result;
    }

    public String change() {
      return change;
    }

    public ToneV1 tone() {
      return tone;
    }
  }

  /**
   * 概览页的多空信号面板。
   *
   * <p>`drivers` 只表达已有数据来源的方向或覆盖率，`bullishText` / `bearishText` 由业务层格式化。
   * 旧模型把四季经营结果按最大值归一化成同尺度柱，柱高既不等于真实金额，也无法解释变化原因。 现在只保留可核对的季度数字表（季度、经营结果、环比）；缺失历史时为空表，不补造季度柱。
   */
  public static final class SignalPanelV1 {
    private final String title;
    private final String stanceLabel;
    private final ToneV1 stanceTone;
    private final SignalBalanceContentV1 balance;
    private final String bullishText;
    private final String bearishText;
    private final List<ProgressItemV1> drivers;
    private final List<QuarterRowV1> quarters;
    private final String quartersTitle;
    private final String footnote;

    public SignalPanelV1(
        String title,
        String stanceLabel,
        ToneV1 stanceTone,
        long bullishWeight,
        long bearishWeight,
        String bullishText,
        String bearishText,
        List<ProgressItemV1> drivers,
        List<QuarterRowV1> quarters,
        String quartersTitle,
        String footnote) {
      this.title = requireText(title, "signal panel title");
      this.stanceLabel = requireText(stanceLabel, "signal stance label");
      this.stanceTone = Objects.requireNonNull(stanceTone, "signal stance tone");
      this.balance = SignalBalanceContentV1.of(bullishWeight, bearishWeight);
      this.bullishText = requireText(bullishText, "bullish text");
      this.bearishText = requireText(bearishText, "bearish text");
      this.drivers = copiedProgressItems(drivers, "signal drivers");
      if (quarters == null) {
        throw new NullPointerException("signal quarters");
      }
      List<QuarterRowV1> copiedQuarters = new ArrayList<QuarterRowV1>(quarters.size());
      for (QuarterRowV1 row : quarters) {
        copiedQuarters.add(Objects.requireNonNull(row, "signal quarter row"));
      }
      this.quarters = Collections.unmodifiableList(copiedQuarters);
      this.quartersTitle = optionalText(quartersTitle);
      this.footnote = optionalText(footnote);
    }

    public String title() {
      return title;
    }

    public String stanceLabel() {
      return stanceLabel;
    }

    public ToneV1 stanceTone() {
      return stanceTone;
    }

    public SignalBalanceContentV1 balance() {
      return balance;
    }

    public String bullishText() {
      return bullishText;
    }

    public String bearishText() {
      return bearishText;
    }

    public List<ProgressItemV1> drivers() {
      return drivers;
    }

    public List<QuarterRowV1> quarters() {
      return quarters;
    }

    public String quartersTitle() {
      return quartersTitle;
    }

    public String footnote() {
      return footnote;
    }
  }

  /** 概览页右侧经营覆盖面板；字段只承载已有覆盖证据和可展示市场标签。 */
  public static final class CoveragePanelV1 {
    private final String title;
    private final String coverageValue;
    private final float coverageProgress;
    private final List<StatV1> stats;
    private final String supplyTitle;
    private final String supplyText;
    private final String marketsTitle;
    private final List<String> marketLabels;
    private final String sourcesTitle;
    private final List<ProgressItemV1> sourcesRows;

    public CoveragePanelV1(
        String title,
        String coverageValue,
        float coverageProgress,
        List<StatV1> stats,
        String supplyTitle,
        String supplyText,
        String marketsTitle,
        List<String> marketLabels,
        String sourcesTitle,
        List<ProgressItemV1> sourceRows) {
      this.title = requireText(title, "coverage panel title");
      this.coverageValue = requireText(coverageValue, "coverage panel value");
      if (!Float.isFinite(coverageProgress) || coverageProgress < 0f || coverageProgress > 1f) {
        throw new IllegalArgumentException("coverage progress must be finite and in [0,1]");
      }
      this.coverageProgress = coverageProgress;
      this.stats = copiedNonNull(stats, "coverage stats");
      this.supplyTitle = optionalText(supplyTitle);
      this.supplyText = optionalText(supplyText);
      this.marketsTitle = optionalText(marketsTitle);
      List<String> markets = new ArrayList<String>();
      if (marketLabels != null) {
        for (String label : marketLabels) {
          String checked = optionalText(label);
          if (!checked.isEmpty()) {
            markets.add(checked);
          }
        }
      }
      this.marketLabels = Collections.unmodifiableList(markets);
      this.sourcesTitle = optionalText(sourcesTitle);
      this.sourcesRows = copiedProgressItems(sourceRows, "coverage sources");
    }

    public String title() {
      return title;
    }

    public String coverageValue() {
      return coverageValue;
    }

    public float coverageProgress() {
      return coverageProgress;
    }

    public List<StatV1> stats() {
      return stats;
    }

    public String supplyTitle() {
      return supplyTitle;
    }

    public String supplyText() {
      return supplyText;
    }

    public String marketsTitle() {
      return marketsTitle;
    }

    public List<String> marketLabels() {
      return marketLabels;
    }

    public String sourcesTitle() {
      return sourcesTitle;
    }

    public List<ProgressItemV1> sourcesRows() {
      return sourcesRows;
    }
  }

  /** 概览页完整内容：指标条、信号面板、覆盖面板与近期新闻。 */
  public static final class OverviewBlockV1 extends BlockV1 {
    private final MetricsBlockV1 metrics;
    private final SignalPanelV1 signal;
    private final CoveragePanelV1 coverage;
    private final NewsFeedBlockV1 news;

    private OverviewBlockV1(
        MetricsBlockV1 metrics,
        SignalPanelV1 signal,
        CoveragePanelV1 coverage,
        NewsFeedBlockV1 news) {
      this.metrics = Objects.requireNonNull(metrics, "overview metrics");
      this.signal = Objects.requireNonNull(signal, "overview signal panel");
      this.coverage = Objects.requireNonNull(coverage, "overview coverage panel");
      this.news = Objects.requireNonNull(news, "overview news block");
    }

    public MetricsBlockV1 metrics() {
      return metrics;
    }

    public SignalPanelV1 signal() {
      return signal;
    }

    public CoveragePanelV1 coverage() {
      return coverage;
    }

    public NewsFeedBlockV1 news() {
      return news;
    }
  }

  /**
   * 经营资产、财务和股东股本共用的分栏内容模型。
   *
   * <p>顶栏与指标条固定，主体分为左侧进度/明细和右侧覆盖/摘要。所有比例在业务层完成归一化， 视图只负责排版和绘制；不存在真实数据的字段由调用方传空列表，不生成占位假值。
   */
  public static final class BreakdownBlockV1 extends BlockV1 {
    private final String title;
    private final String subtitle;
    private final List<MetricV1> metrics;
    private final String primaryTitle;
    private final List<ProgressItemV1> primaryRows;
    private final String coverageTitle;
    private final List<String> coverageChips;
    private final String coverageNote;
    private final float coverageProgress;
    private final String coverageValue;
    private final String detailTitle;
    private final List<DetailRowV1> detailRows;
    private final String summaryTitle;
    private final List<KeyValueV1> summaryRows;

    public BreakdownBlockV1(
        String title,
        String subtitle,
        List<MetricV1> metrics,
        String primaryTitle,
        List<ProgressItemV1> primaryRows,
        String coverageTitle,
        List<String> coverageChips,
        String coverageNote,
        float coverageProgress,
        String coverageValue,
        String detailTitle,
        List<DetailRowV1> detailRows,
        String summaryTitle,
        List<KeyValueV1> summaryRows) {
      this.title = requireText(title, "breakdown title");
      this.subtitle = optionalText(subtitle);
      if (metrics == null || metrics.isEmpty()) {
        throw new IllegalArgumentException("breakdown requires at least one metric");
      }
      List<MetricV1> copiedMetrics = new ArrayList<MetricV1>(metrics.size());
      for (MetricV1 metric : metrics) {
        copiedMetrics.add(Objects.requireNonNull(metric, "breakdown metric"));
      }
      this.metrics = Collections.unmodifiableList(copiedMetrics);
      this.primaryTitle = requireText(primaryTitle, "breakdown primary title");
      this.primaryRows = copiedProgressItems(primaryRows, "breakdown primary rows");
      this.coverageTitle = requireText(coverageTitle, "breakdown coverage title");
      List<String> chips = new ArrayList<String>();
      if (coverageChips != null) {
        for (String chip : coverageChips) {
          String checked = optionalText(chip);
          if (!checked.isEmpty()) {
            chips.add(checked);
          }
        }
      }
      this.coverageChips = Collections.unmodifiableList(chips);
      this.coverageNote = optionalText(coverageNote);
      if (!Float.isFinite(coverageProgress) || coverageProgress < 0f || coverageProgress > 1f) {
        throw new IllegalArgumentException("breakdown coverage progress must be in [0,1]");
      }
      this.coverageProgress = coverageProgress;
      this.coverageValue = optionalText(coverageValue);
      this.detailTitle = requireText(detailTitle, "breakdown detail title");
      this.detailRows = copiedDetailRows(detailRows);
      this.summaryTitle = requireText(summaryTitle, "breakdown summary title");
      this.summaryRows = copiedKeyValues(summaryRows);
    }

    public String title() {
      return title;
    }

    public String subtitle() {
      return subtitle;
    }

    public List<MetricV1> metrics() {
      return metrics;
    }

    public String primaryTitle() {
      return primaryTitle;
    }

    public List<ProgressItemV1> primaryRows() {
      return primaryRows;
    }

    public String coverageTitle() {
      return coverageTitle;
    }

    public List<String> coverageChips() {
      return coverageChips;
    }

    public String coverageNote() {
      return coverageNote;
    }

    public float coverageProgress() {
      return coverageProgress;
    }

    public String coverageValue() {
      return coverageValue;
    }

    public String detailTitle() {
      return detailTitle;
    }

    public List<DetailRowV1> detailRows() {
      return detailRows;
    }

    public String summaryTitle() {
      return summaryTitle;
    }

    public List<KeyValueV1> summaryRows() {
      return summaryRows;
    }
  }

  /** 公司覆盖率、经营进度等共享进度面板块。 */
  public static final class ProgressBlockV1 extends BlockV1 {
    private final UiProgressPanelContentV1 content;

    private ProgressBlockV1(UiProgressPanelContentV1 content) {
      this.content = Objects.requireNonNull(content, "progress content");
    }

    public UiProgressPanelContentV1 content() {
      return content;
    }
  }

  /** 新闻正文内需要独立着色的精确子串；显式 ARGB 优先，否则在绘制时解析语义主题色。 */
  public static final class NewsHighlightV1 {
    private final String text;
    private final ToneV1 tone;
    private final int colorArgb;

    /** 创建跟随当前主题解析的语义高亮。 */
    public NewsHighlightV1(String text, ToneV1 tone) {
      this(text, tone, 0);
    }

    /** 创建携带公司/势力识别色的显式高亮。 */
    public NewsHighlightV1(String text, int colorArgb) {
      this(text, ToneV1.TEXT, colorArgb);
    }

    private NewsHighlightV1(String text, ToneV1 tone, int colorArgb) {
      String checked = Objects.requireNonNull(text, "text").trim();
      if (checked.isEmpty()) {
        throw new IllegalArgumentException("news highlight text must not be blank");
      }
      this.text = checked;
      this.tone = Objects.requireNonNull(tone, "tone");
      if (colorArgb != 0 && (colorArgb >>> 24) == 0) {
        throw new IllegalArgumentException("news highlight color must be visible");
      }
      this.colorArgb = colorArgb;
    }

    public String text() {
      return text;
    }

    public ToneV1 tone() {
      return tone;
    }

    /** 返回显式 ARGB；零值表示绘制时从 tone 解析。 */
    public int colorArgb() {
      return colorArgb;
    }
  }

  /**
   * 一条已格式化的公司新闻卡片。
   *
   * <p>标题、正文和高亮子串均由调用方结合统一语言包与稳定事件身份生成；本 DTO 不拼接语言、 不在绘制阶段查表，也不修改公司或市场状态。`rowId`
   * 只用于测试和稳定检索，不进入业务哈希。
   */
  public static final class NewsCardV1 {
    private final String rowId;
    private final String date;
    private final String category;
    private final NewsCategoryV1 categoryKind;
    private final String title;
    private final String summary;
    private final String body;
    private final String market;
    private final String bias;
    private final ToneV1 tone;
    private final List<NewsHighlightV1> bodyHighlights;
    private final Runnable openAction;

    public NewsCardV1(
        String rowId,
        String date,
        String category,
        String title,
        String body,
        String market,
        String bias,
        ToneV1 tone) {
      this(
          rowId,
          date,
          category,
          NewsCategoryV1.ALL,
          title,
          "",
          body,
          market,
          bias,
          tone,
          Collections.<NewsHighlightV1>emptyList(),
          NO_OP);
    }

    /** 创建带精确子串高亮的新闻卡片；空列表保持普通纯色正文。 */
    public NewsCardV1(
        String rowId,
        String date,
        String category,
        String title,
        String body,
        String market,
        String bias,
        ToneV1 tone,
        List<NewsHighlightV1> bodyHighlights) {
      this(
          rowId,
          date,
          category,
          NewsCategoryV1.ALL,
          title,
          "",
          body,
          market,
          bias,
          tone,
          bodyHighlights,
          NO_OP);
    }

    /**
     * 创建可打开新闻详情的完整卡片。
     *
     * <p>`summary` 用于列表摘要，允许为空并由正文首段派生；`body` 始终保留完整长文案供弹窗滚动阅读。 `categoryKind` 只用于稳定筛选，`category`
     * 才是当前语言下显示在卡片上的分类标签。
     */
    public NewsCardV1(
        String rowId,
        String date,
        String category,
        NewsCategoryV1 categoryKind,
        String title,
        String summary,
        String body,
        String market,
        String bias,
        ToneV1 tone,
        List<NewsHighlightV1> bodyHighlights,
        Runnable openAction) {
      String checkedId = Objects.requireNonNull(rowId, "rowId").trim();
      if (checkedId.isEmpty()) {
        throw new IllegalArgumentException("news card rowId must not be blank");
      }
      this.rowId = checkedId;
      this.date = Objects.requireNonNull(date, "date");
      this.category = Objects.requireNonNull(category, "category");
      this.categoryKind = Objects.requireNonNull(categoryKind, "categoryKind");
      this.title = requireText(title, "news card title");
      String checkedBody = requireText(body, "news card body");
      this.body = checkedBody;
      String checkedSummary = optionalText(summary);
      this.summary = checkedSummary.isEmpty() ? firstParagraph(checkedBody) : checkedSummary;
      this.market = Objects.requireNonNull(market, "market");
      this.bias = Objects.requireNonNull(bias, "bias");
      this.tone = Objects.requireNonNull(tone, "tone");
      List<NewsHighlightV1> copied = new ArrayList<NewsHighlightV1>();
      if (bodyHighlights != null) {
        for (NewsHighlightV1 highlight : bodyHighlights) {
          copied.add(Objects.requireNonNull(highlight, "news highlight"));
        }
      }
      this.bodyHighlights = Collections.unmodifiableList(copied);
      this.openAction =
          openAction == null ? NO_OP : Objects.requireNonNull(openAction, "openAction");
    }

    public String rowId() {
      return rowId;
    }

    public String date() {
      return date;
    }

    public String category() {
      return category;
    }

    public NewsCategoryV1 categoryKind() {
      return categoryKind;
    }

    public String title() {
      return title;
    }

    /** 返回列表中展示的首段摘要；完整正文始终由 {@link #body()} 提供。 */
    public String summary() {
      return summary;
    }

    public String body() {
      return body;
    }

    public String market() {
      return market;
    }

    public String bias() {
      return bias;
    }

    public ToneV1 tone() {
      return tone;
    }

    /** 返回正文和标题可复用的精确子串高亮；未命中的子串不会影响普通绘制。 */
    public List<NewsHighlightV1> bodyHighlights() {
      return bodyHighlights;
    }

    /** 执行卡片点击动作；生产 Presenter 用它登记待打开的新闻详情。 */
    public Runnable openAction() {
      return openAction;
    }
  }

  /** 纵向排列的公司新闻卡片组；可选标题与“查看全部”入口供概览页复用。 */
  public static final class NewsFeedBlockV1 extends BlockV1 {
    private final String title;
    private final String viewAllLabel;
    private final Runnable viewAllAction;
    private final List<NewsCardV1> cards;

    private NewsFeedBlockV1(List<NewsCardV1> cards) {
      this("", "", NO_OP, cards);
    }

    private NewsFeedBlockV1(
        String title, String viewAllLabel, Runnable viewAllAction, List<NewsCardV1> cards) {
      this.title = optionalText(title);
      this.viewAllLabel = optionalText(viewAllLabel);
      this.viewAllAction =
          viewAllAction == null ? NO_OP : Objects.requireNonNull(viewAllAction, "viewAllAction");
      if (cards == null) {
        throw new IllegalArgumentException("news feed cards must not be null");
      }
      List<NewsCardV1> copied = new ArrayList<NewsCardV1>(cards.size());
      for (NewsCardV1 card : cards) {
        copied.add(Objects.requireNonNull(card, "news card"));
      }
      this.cards = Collections.unmodifiableList(copied);
    }

    public String title() {
      return title;
    }

    public String viewAllLabel() {
      return viewAllLabel;
    }

    public boolean hasViewAllAction() {
      return !viewAllLabel.isEmpty();
    }

    public Runnable viewAllAction() {
      return viewAllAction;
    }

    public List<NewsCardV1> cards() {
      return cards;
    }
  }

  /** 新闻页顶部的稳定筛选按钮。 */
  public static final class NewsFilterV1 {
    private final String id;
    private final String label;
    private final boolean selected;
    private final boolean enabled;
    private final Runnable activation;

    public NewsFilterV1(
        String id, String label, boolean selected, boolean enabled, Runnable activation) {
      this.id = requireText(id, "news filter id");
      this.label = requireText(label, "news filter label");
      this.selected = selected;
      this.enabled = enabled;
      this.activation = Objects.requireNonNull(activation, "news filter activation");
    }

    public String id() {
      return id;
    }

    public String label() {
      return label;
    }

    public boolean selected() {
      return selected;
    }

    public boolean enabled() {
      return enabled;
    }

    public Runnable activation() {
      return activation;
    }
  }

  /** 完整新闻页的筛选栏、卡片列表和空状态。 */
  public static final class NewsBoardBlockV1 extends BlockV1 {
    private final String title;
    private final List<NewsFilterV1> filters;
    private final String periodLabel;
    private final List<NewsCardV1> cards;
    private final String emptyMessage;

    private NewsBoardBlockV1(
        String title,
        List<NewsFilterV1> filters,
        String periodLabel,
        List<NewsCardV1> cards,
        String emptyMessage) {
      this.title = requireText(title, "news board title");
      if (filters == null || filters.isEmpty()) {
        throw new IllegalArgumentException("news board requires at least one filter");
      }
      List<NewsFilterV1> copiedFilters = new ArrayList<NewsFilterV1>(filters.size());
      Set<String> ids = new java.util.HashSet<String>();
      for (NewsFilterV1 filter : filters) {
        NewsFilterV1 checked = Objects.requireNonNull(filter, "news filter");
        if (!ids.add(checked.id)) {
          throw new IllegalArgumentException("duplicate news filter id: " + checked.id);
        }
        copiedFilters.add(checked);
      }
      this.filters = Collections.unmodifiableList(copiedFilters);
      this.periodLabel = optionalText(periodLabel);
      List<NewsCardV1> copiedCards = new ArrayList<NewsCardV1>();
      if (cards != null) {
        for (NewsCardV1 card : cards) {
          copiedCards.add(Objects.requireNonNull(card, "news card"));
        }
      }
      this.cards = Collections.unmodifiableList(copiedCards);
      this.emptyMessage = requireText(emptyMessage, "news board empty message");
    }

    public String title() {
      return title;
    }

    public List<NewsFilterV1> filters() {
      return filters;
    }

    public String periodLabel() {
      return periodLabel;
    }

    public List<NewsCardV1> cards() {
      return cards;
    }

    public String emptyMessage() {
      return emptyMessage;
    }
  }

  /** 固定在正文底部的分页状态与动作。 */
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
  private final int selectedIndex;
  private final List<BlockV1> blocks;
  private final PagerV1 pager;
  private static final Runnable NO_OP =
      new Runnable() {
        @Override
        public void run() {
          // 无动作卡片只用于离屏示意或纯只读状态，生产入口必须显式替换为真实回调。
        }
      };

  /** 创建一份完整公司正文；分页为空时正文占满剩余高度。 */
  public CompanyResearchContentV1(
      List<String> tabLabels, int selectedIndex, List<BlockV1> blocks, PagerV1 pager) {
    if (tabLabels == null || tabLabels.isEmpty()) {
      throw new IllegalArgumentException("company research requires at least one tab");
    }
    List<String> copiedTabs = new ArrayList<String>(tabLabels.size());
    for (String label : tabLabels) {
      copiedTabs.add(Objects.requireNonNull(label, "tab label"));
    }
    if (selectedIndex < 0 || selectedIndex >= copiedTabs.size()) {
      throw new IllegalArgumentException("selected tab index is outside tab range");
    }
    List<BlockV1> copiedBlocks = new ArrayList<BlockV1>();
    if (blocks != null) {
      for (BlockV1 block : blocks) {
        copiedBlocks.add(Objects.requireNonNull(block, "block"));
      }
    }
    this.tabLabels = Collections.unmodifiableList(copiedTabs);
    this.selectedIndex = selectedIndex;
    this.blocks = Collections.unmodifiableList(copiedBlocks);
    this.pager = pager;
  }

  /** 创建一段文字块。 */
  public static TextBlockV1 text(TextRoleV1 role, ToneV1 tone, String text) {
    return new TextBlockV1(role, tone, text, Collections.<UiTextHighlightV1>emptyList());
  }

  /** 创建只在多个精确子串上使用独立颜色的文字块。 */
  public static TextBlockV1 highlightedText(
      TextRoleV1 role, ToneV1 tone, String text, UiTextHighlightV1... highlights) {
    List<UiTextHighlightV1> copied = new ArrayList<UiTextHighlightV1>();
    if (highlights != null) {
      Collections.addAll(copied, highlights);
    }
    return new TextBlockV1(role, tone, text, copied);
  }

  /** 创建表格块；空行集仍显示带标题和表头的空表。 */
  public static TableBlockV1 table(String title, List<ColumnV1> columns, List<RowV1> rows) {
    return new TableBlockV1(title, columns, rows);
  }

  /** 创建只保留两侧权重的多空 PK 条。 */
  public static SignalBalanceBlockV1 signalBalance(long bullishWeight, long bearishWeight) {
    return new SignalBalanceBlockV1(SignalBalanceContentV1.of(bullishWeight, bearishWeight));
  }

  /** 创建一组公司指标卡。 */
  public static MetricsBlockV1 metrics(String title, List<MetricV1> metrics) {
    return new MetricsBlockV1(title, metrics);
  }

  /** 创建公司页进度面板。 */
  public static ProgressBlockV1 progress(UiProgressPanelContentV1 content) {
    return new ProgressBlockV1(content);
  }

  /** 创建一组公司新闻卡片；空列表渲染为空组而不是伪造新闻。 */
  public static NewsFeedBlockV1 newsFeed(List<NewsCardV1> cards) {
    return new NewsFeedBlockV1(cards);
  }

  /** 创建带标题和“查看全部”入口的近期新闻组。 */
  public static NewsFeedBlockV1 newsFeed(
      String title, String viewAllLabel, Runnable viewAllAction, List<NewsCardV1> cards) {
    return new NewsFeedBlockV1(title, viewAllLabel, viewAllAction, cards);
  }

  /** 创建公司概览仪表盘块。 */
  public static OverviewBlockV1 overview(
      MetricsBlockV1 metrics,
      SignalPanelV1 signal,
      CoveragePanelV1 coverage,
      NewsFeedBlockV1 news) {
    return new OverviewBlockV1(metrics, signal, coverage, news);
  }

  /** 创建经营资产、财务或股东股本共用的分栏内容块。 */
  public static BreakdownBlockV1 breakdown(
      String title,
      String subtitle,
      List<MetricV1> metrics,
      String primaryTitle,
      List<ProgressItemV1> primaryRows,
      String coverageTitle,
      List<String> coverageChips,
      String coverageNote,
      float coverageProgress,
      String coverageValue,
      String detailTitle,
      List<DetailRowV1> detailRows,
      String summaryTitle,
      List<KeyValueV1> summaryRows) {
    return new BreakdownBlockV1(
        title,
        subtitle,
        metrics,
        primaryTitle,
        primaryRows,
        coverageTitle,
        coverageChips,
        coverageNote,
        coverageProgress,
        coverageValue,
        detailTitle,
        detailRows,
        summaryTitle,
        summaryRows);
  }

  /** 创建完整新闻页内容。 */
  public static NewsBoardBlockV1 newsBoard(
      String title,
      List<NewsFilterV1> filters,
      String periodLabel,
      List<NewsCardV1> cards,
      String emptyMessage) {
    return new NewsBoardBlockV1(title, filters, periodLabel, cards, emptyMessage);
  }

  private static String optionalText(String value) {
    return value == null ? "" : value.trim();
  }

  private static String firstParagraph(String body) {
    String checked = requireText(body, "news card body");
    int split = checked.indexOf("\n\n");
    return split > 0 ? checked.substring(0, split).trim() : checked;
  }

  private static <T> List<T> copiedNonNull(List<T> values, String label) {
    List<T> copied = new ArrayList<T>();
    if (values != null) {
      for (T value : values) {
        copied.add(Objects.requireNonNull(value, label));
      }
    }
    return Collections.unmodifiableList(copied);
  }

  private static List<ProgressItemV1> copiedProgressItems(
      List<ProgressItemV1> values, String label) {
    return copiedNonNull(values, label);
  }

  private static List<DetailRowV1> copiedDetailRows(List<DetailRowV1> values) {
    return copiedNonNull(values, "breakdown detail row");
  }

  private static List<KeyValueV1> copiedKeyValues(List<KeyValueV1> values) {
    return copiedNonNull(values, "breakdown summary row");
  }

  private static String requireText(String value, String label) {
    String checked = Objects.requireNonNull(value, label).trim();
    if (checked.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be blank");
    }
    return checked;
  }

  public List<String> tabLabels() {
    return tabLabels;
  }

  public int selectedIndex() {
    return selectedIndex;
  }

  public List<BlockV1> blocks() {
    return blocks;
  }

  public PagerV1 pager() {
    return pager;
  }
}
