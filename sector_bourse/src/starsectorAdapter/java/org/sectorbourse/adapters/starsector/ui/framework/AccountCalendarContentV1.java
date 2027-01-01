/*
 * 职责：声明账户独立交易日历在月历/年历、金额/百分比下的完整不可变内容。
 * 数据流：Presenter 将真实每日账本与格式化结果装入派生类，生产视图和离线预览共同消费。
 * 不变量：月历固定 30 个游戏日并附带一条累计曲线与四类资金变化归因；年历固定 4 项指标与 12 个月；
 * 所有比例位于 [0,1]，方向性归因使用带符号比例以保留流入/流出方向。
 * 边界：不读取日期时钟、不计算盈亏，也不绘制像素；非法数量在构造期拒绝。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 交易日历主区的声明式内容。 */
public abstract class AccountCalendarContentV1 {
  /** 顶部工具栏：返回账户、范围、时间导航与金额/百分比切换。 */
  public static final class ToolbarV1 {
    private final List<String> scopeLabels;
    private final int selectedScope;
    private final Tabs.SelectionListener scopeListener;
    private final String previousLabel;
    private final boolean previousEnabled;
    private final Runnable previousAction;
    private final String periodLabel;
    private final String nextLabel;
    private final boolean nextEnabled;
    private final Runnable nextAction;
    private final List<String> metricLabels;
    private final int selectedMetric;
    private final Tabs.SelectionListener metricListener;
    private final String closeLabel;
    private final Runnable closeAction;

    public ToolbarV1(
        List<String> scopeLabels,
        int selectedScope,
        Tabs.SelectionListener scopeListener,
        String previousLabel,
        boolean previousEnabled,
        Runnable previousAction,
        String periodLabel,
        String nextLabel,
        boolean nextEnabled,
        Runnable nextAction,
        List<String> metricLabels,
        int selectedMetric,
        Tabs.SelectionListener metricListener,
        String closeLabel,
        Runnable closeAction) {
      if (scopeLabels == null || scopeLabels.size() != 2) {
        throw new IllegalArgumentException("calendar scope requires two labels");
      }
      this.scopeLabels = immutableText(scopeLabels, "calendar scope label");
      if (selectedScope < 0 || selectedScope >= 2) {
        throw new IllegalArgumentException("selected calendar scope must be 0 or 1");
      }
      this.selectedScope = selectedScope;
      this.scopeListener = Objects.requireNonNull(scopeListener, "scope listener");
      this.previousLabel = requireText(previousLabel, "previous label");
      this.previousEnabled = previousEnabled;
      this.previousAction = Objects.requireNonNull(previousAction, "previous action");
      this.periodLabel = requireText(periodLabel, "period label");
      this.nextLabel = requireText(nextLabel, "next label");
      this.nextEnabled = nextEnabled;
      this.nextAction = Objects.requireNonNull(nextAction, "next action");
      if (metricLabels == null || metricLabels.size() != 2) {
        throw new IllegalArgumentException("calendar metric requires two labels");
      }
      this.metricLabels = immutableText(metricLabels, "calendar metric label");
      if (selectedMetric < 0 || selectedMetric >= 2) {
        throw new IllegalArgumentException("selected calendar metric must be 0 or 1");
      }
      this.selectedMetric = selectedMetric;
      this.metricListener = Objects.requireNonNull(metricListener, "metric listener");
      this.closeLabel = requireText(closeLabel, "calendar close label");
      // 关闭回调必须由调用方提供，禁止由只读视图直接改写会话或伪造一个无动作按钮。
      this.closeAction = Objects.requireNonNull(closeAction, "close action");
    }

    public List<String> scopeLabels() {
      return scopeLabels;
    }

    public int selectedScope() {
      return selectedScope;
    }

    public Tabs.SelectionListener scopeListener() {
      return scopeListener;
    }

    public String previousLabel() {
      return previousLabel;
    }

    public boolean previousEnabled() {
      return previousEnabled;
    }

    public Runnable previousAction() {
      return previousAction;
    }

    public String periodLabel() {
      return periodLabel;
    }

    public String nextLabel() {
      return nextLabel;
    }

    public boolean nextEnabled() {
      return nextEnabled;
    }

    public Runnable nextAction() {
      return nextAction;
    }

    public List<String> metricLabels() {
      return metricLabels;
    }

    public int selectedMetric() {
      return selectedMetric;
    }

    public Tabs.SelectionListener metricListener() {
      return metricListener;
    }

    public String closeLabel() {
      return closeLabel;
    }

    public Runnable closeAction() {
      return closeAction;
    }
  }

  /** 可点击的单日格；月历用于 30 个主格，年历用于 12 个月内的 360 个格。 */
  public static final class CellV1 {
    private final int dayOfMonth;
    private final String dayLabel;
    private final String valueLabel;
    private final UiSemanticToneV1 tone;
    private final boolean observed;
    private final boolean selected;
    private final boolean enabled;
    private final Runnable activation;

    public CellV1(
        int dayOfMonth,
        String dayLabel,
        String valueLabel,
        UiSemanticToneV1 tone,
        boolean observed,
        boolean selected,
        boolean enabled,
        Runnable activation) {
      if (dayOfMonth < 1 || dayOfMonth > 30) {
        throw new IllegalArgumentException("calendar cell day must be in 1..30");
      }
      this.dayOfMonth = dayOfMonth;
      this.dayLabel = requireText(dayLabel, "cell day label");
      this.valueLabel = valueLabel == null ? "" : valueLabel.trim();
      this.tone = Objects.requireNonNull(tone, "cell tone");
      this.observed = observed;
      this.selected = selected;
      this.enabled = enabled;
      this.activation = Objects.requireNonNull(activation, "cell activation");
    }

    public int dayOfMonth() {
      return dayOfMonth;
    }

    public String dayLabel() {
      return dayLabel;
    }

    public String valueLabel() {
      return valueLabel;
    }

    public UiSemanticToneV1 tone() {
      return tone;
    }

    public boolean observed() {
      return observed;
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

  /** 累计曲线卡。 */
  public static final class CumulativeChartV1 {
    private final String title;
    private final String headline;
    private final UiSemanticToneV1 headlineTone;
    private final List<Float> points;
    private final String axisStart;
    private final String axisMiddle;
    private final String axisEnd;
    private final int selectedPointIndex;

    public CumulativeChartV1(
        String title,
        String headline,
        UiSemanticToneV1 headlineTone,
        List<Float> points,
        String axisStart,
        String axisMiddle,
        String axisEnd,
        int selectedPointIndex) {
      this.title = requireText(title, "chart title");
      this.headline = requireText(headline, "chart headline");
      this.headlineTone = Objects.requireNonNull(headlineTone, "chart tone");
      if (points == null || points.isEmpty()) {
        throw new IllegalArgumentException("cumulative chart requires points");
      }
      List<Float> copied = new ArrayList<Float>(points.size());
      for (Float point : points) {
        Float checked = Objects.requireNonNull(point, "chart point");
        if (!Float.isFinite(checked.floatValue())) {
          throw new IllegalArgumentException("chart point must be finite");
        }
        copied.add(checked);
      }
      this.points = Collections.unmodifiableList(copied);
      this.axisStart = requireText(axisStart, "chart start axis");
      this.axisMiddle = requireText(axisMiddle, "chart middle axis");
      this.axisEnd = requireText(axisEnd, "chart end axis");
      if (selectedPointIndex < -1 || selectedPointIndex >= copied.size()) {
        throw new IllegalArgumentException("selected chart point index is out of range");
      }
      this.selectedPointIndex = selectedPointIndex;
    }

    public String title() {
      return title;
    }

    public String headline() {
      return headline;
    }

    public UiSemanticToneV1 headlineTone() {
      return headlineTone;
    }

    public List<Float> points() {
      return points;
    }

    public String axisStart() {
      return axisStart;
    }

    public String axisMiddle() {
      return axisMiddle;
    }

    public String axisEnd() {
      return axisEnd;
    }

    /** 返回当前选中日期在曲线点集中的下标；选中日不在已观察区间时为 -1。 */
    public int selectedPointIndex() {
      return selectedPointIndex;
    }
  }

  /**
   * 月度资金变化的一类可解释来源。
   *
   * <p>{@code signedFraction} 以本月最大绝对贡献归一化并保留正负号，用来把条从零线向左或向右展开； 它只表达同类之间的相对量级，不把不同口径的金额相加伪造利润。
   */
  public static final class ContributionV1 {
    private final String label;
    private final String valueText;
    private final float signedFraction;
    private final UiSemanticToneV1 tone;

    public ContributionV1(
        String label, String valueText, float signedFraction, UiSemanticToneV1 tone) {
      this.label = requireText(label, "contribution label");
      this.valueText = requireText(valueText, "contribution value");
      if (!Float.isFinite(signedFraction) || signedFraction < -1f || signedFraction > 1f) {
        throw new IllegalArgumentException("contribution fraction must be in [-1,1]");
      }
      this.signedFraction = signedFraction;
      this.tone = Objects.requireNonNull(tone, "contribution tone");
    }

    public String label() {
      return label;
    }

    public String valueText() {
      return valueText;
    }

    public float signedFraction() {
      return signedFraction;
    }

    public UiSemanticToneV1 tone() {
      return tone;
    }
  }

  /**
   * 月度资金变化归因卡。
   *
   * <p>这里故意不沿用日盈亏直方图：直方图只能告诉玩家“有多少天涨跌落在某区间”，既看不到具体日期， 也不能回答收益从哪里来。归因卡直接列出已实现交易、股息、费用与借券以及浮动估值/其他残差，
   * 四个数围绕同一个月度净额解释来源；其中“其他”是契约定义的残差类别，不冒充已实现利润。
   */
  public static final class AttributionV1 {
    private final String title;
    private final String caption;
    private final List<ContributionV1> rows;

    public AttributionV1(String title, String caption, List<ContributionV1> rows) {
      this.title = requireText(title, "attribution title");
      this.caption = requireText(caption, "attribution caption");
      if (rows == null || rows.isEmpty()) {
        throw new IllegalArgumentException("attribution requires rows");
      }
      List<ContributionV1> copied = new ArrayList<ContributionV1>(rows.size());
      for (ContributionV1 row : rows) {
        copied.add(Objects.requireNonNull(row, "attribution row"));
      }
      this.rows = Collections.unmodifiableList(copied);
    }

    public String title() {
      return title;
    }

    public String caption() {
      return caption;
    }

    public List<ContributionV1> rows() {
      return rows;
    }
  }

  /** 年历顶部单张摘要卡。 */
  public static final class YearMetricV1 {
    private final String label;
    private final String value;
    private final UiSemanticToneV1 tone;

    public YearMetricV1(String label, String value, UiSemanticToneV1 tone) {
      this.label = requireText(label, "year metric label");
      this.value = requireText(value, "year metric value");
      this.tone = Objects.requireNonNull(tone, "year metric tone");
    }

    public String label() {
      return label;
    }

    public String value() {
      return value;
    }

    public UiSemanticToneV1 tone() {
      return tone;
    }
  }

  /** 年历中的单个游戏月卡。 */
  public static final class YearMonthV1 {
    private final int month;
    private final String title;
    private final String total;
    private final UiSemanticToneV1 totalTone;
    private final boolean selected;
    private final List<CellV1> days;

    public YearMonthV1(
        int month,
        String title,
        String total,
        UiSemanticToneV1 totalTone,
        boolean selected,
        List<CellV1> days) {
      if (month < 1 || month > 12) {
        throw new IllegalArgumentException("year month must be in 1..12");
      }
      this.month = month;
      this.title = requireText(title, "year month title");
      this.total = requireText(total, "year month total");
      this.totalTone = Objects.requireNonNull(totalTone, "year month tone");
      this.selected = selected;
      if (days == null || days.size() != 30) {
        throw new IllegalArgumentException("year month requires 30 day cells");
      }
      List<CellV1> copied = new ArrayList<CellV1>(30);
      for (int index = 0; index < days.size(); index++) {
        CellV1 cell = Objects.requireNonNull(days.get(index), "year day cell");
        if (cell.dayOfMonth() != index + 1) {
          throw new IllegalArgumentException("year month days must be ordered 1..30");
        }
        copied.add(cell);
      }
      this.days = Collections.unmodifiableList(copied);
    }

    public int month() {
      return month;
    }

    public String title() {
      return title;
    }

    public String total() {
      return total;
    }

    public UiSemanticToneV1 totalTone() {
      return totalTone;
    }

    public boolean selected() {
      return selected;
    }

    public List<CellV1> days() {
      return days;
    }
  }

  /** 月历主视图内容。 */
  public static final class MonthV1 extends AccountCalendarContentV1 {
    private final List<CellV1> days;
    private final CumulativeChartV1 cumulative;
    private final AttributionV1 attribution;

    public MonthV1(
        ToolbarV1 toolbar,
        boolean percentMode,
        List<CellV1> days,
        CumulativeChartV1 cumulative,
        AttributionV1 attribution) {
      super(toolbar, percentMode);
      if (days == null || days.size() != 30) {
        throw new IllegalArgumentException("month calendar requires 30 cells");
      }
      List<CellV1> copiedDays = new ArrayList<CellV1>(30);
      for (int index = 0; index < days.size(); index++) {
        CellV1 cell = Objects.requireNonNull(days.get(index), "month cell");
        if (cell.dayOfMonth() != index + 1) {
          throw new IllegalArgumentException("month cells must be ordered 1..30");
        }
        copiedDays.add(cell);
      }
      this.days = Collections.unmodifiableList(copiedDays);
      this.cumulative = Objects.requireNonNull(cumulative, "cumulative chart");
      this.attribution = Objects.requireNonNull(attribution, "attribution");
    }

    public List<CellV1> days() {
      return days;
    }

    public CumulativeChartV1 cumulative() {
      return cumulative;
    }

    public AttributionV1 attribution() {
      return attribution;
    }
  }

  /** 年历主视图内容。 */
  public static final class YearV1 extends AccountCalendarContentV1 {
    private final List<YearMetricV1> metrics;
    private final List<YearMonthV1> months;

    public YearV1(
        ToolbarV1 toolbar,
        boolean percentMode,
        List<YearMetricV1> metrics,
        List<YearMonthV1> months) {
      super(toolbar, percentMode);
      if (metrics == null || metrics.size() != 4) {
        throw new IllegalArgumentException("year calendar requires four metrics");
      }
      List<YearMetricV1> copiedMetrics = new ArrayList<YearMetricV1>(4);
      for (YearMetricV1 metric : metrics) {
        copiedMetrics.add(Objects.requireNonNull(metric, "year metric"));
      }
      this.metrics = Collections.unmodifiableList(copiedMetrics);
      if (months == null || months.size() != 12) {
        throw new IllegalArgumentException("year calendar requires twelve months");
      }
      List<YearMonthV1> copiedMonths = new ArrayList<YearMonthV1>(12);
      for (int index = 0; index < months.size(); index++) {
        YearMonthV1 month = Objects.requireNonNull(months.get(index), "year month");
        if (month.month() != index + 1) {
          throw new IllegalArgumentException("year months must be ordered 1..12");
        }
        copiedMonths.add(month);
      }
      this.months = Collections.unmodifiableList(copiedMonths);
    }

    public List<YearMetricV1> metrics() {
      return metrics;
    }

    public List<YearMonthV1> months() {
      return months;
    }
  }

  private final ToolbarV1 toolbar;
  private final boolean percentMode;

  private AccountCalendarContentV1(ToolbarV1 toolbar, boolean percentMode) {
    this.toolbar = Objects.requireNonNull(toolbar, "toolbar");
    this.percentMode = percentMode;
  }

  public ToolbarV1 toolbar() {
    return toolbar;
  }

  public boolean percentMode() {
    return percentMode;
  }

  private static List<String> immutableText(List<String> source, String label) {
    List<String> copied = new ArrayList<String>(source.size());
    for (String value : source) {
      copied.add(requireText(value, label));
    }
    return Collections.unmodifiableList(copied);
  }

  private static String requireText(String value, String label) {
    String checked = value == null ? "" : value.trim();
    if (checked.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be blank");
    }
    return checked;
  }
}
