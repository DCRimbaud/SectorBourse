/*
 * 职责：声明账户独立交易日历在月历/年历、金额/百分比下的完整不可变内容。
 * 数据流：Presenter 将真实每日账本与格式化结果装入派生类，生产视图和离线预览共同消费。
 * 不变量：月历固定 30 个游戏日、6 个五日区间；年历固定 4 项指标与 12 个月；所有比例位于 [0,1]。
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

  /** 月历下方六个五日区间的统计卡。 */
  public static final class DayBlockV1 {
    private final String label;
    private final String detail;
    private final String value;
    private final float fraction;
    private final UiSemanticToneV1 tone;

    public DayBlockV1(
        String label, String detail, String value, float fraction, UiSemanticToneV1 tone) {
      this.label = requireText(label, "day block label");
      this.detail = requireText(detail, "day block detail");
      this.value = requireText(value, "day block value");
      if (!Float.isFinite(fraction) || fraction < 0f || fraction > 1f) {
        throw new IllegalArgumentException("day block fraction must be in [0,1]");
      }
      this.fraction = fraction;
      this.tone = Objects.requireNonNull(tone, "day block tone");
    }

    public String label() {
      return label;
    }

    public String detail() {
      return detail;
    }

    public String value() {
      return value;
    }

    public float fraction() {
      return fraction;
    }

    public UiSemanticToneV1 tone() {
      return tone;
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

    public CumulativeChartV1(
        String title,
        String headline,
        UiSemanticToneV1 headlineTone,
        List<Float> points,
        String axisStart,
        String axisMiddle,
        String axisEnd) {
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
  }

  /** 分布直方图单柱。 */
  public static final class DistributionBarV1 {
    private final String label;
    private final int count;
    private final UiSemanticToneV1 tone;

    public DistributionBarV1(String label, int count, UiSemanticToneV1 tone) {
      this.label = requireText(label, "distribution label");
      if (count < 0) {
        throw new IllegalArgumentException("distribution count must not be negative");
      }
      this.count = count;
      this.tone = Objects.requireNonNull(tone, "distribution tone");
    }

    public String label() {
      return label;
    }

    public int count() {
      return count;
    }

    public UiSemanticToneV1 tone() {
      return tone;
    }
  }

  /** 日盈亏分布卡。 */
  public static final class DistributionV1 {
    private final String title;
    private final List<DistributionBarV1> bars;

    public DistributionV1(String title, List<DistributionBarV1> bars) {
      this.title = requireText(title, "distribution title");
      if (bars == null || bars.isEmpty()) {
        throw new IllegalArgumentException("distribution requires bars");
      }
      List<DistributionBarV1> copied = new ArrayList<DistributionBarV1>(bars.size());
      for (DistributionBarV1 bar : bars) {
        copied.add(Objects.requireNonNull(bar, "distribution bar"));
      }
      this.bars = Collections.unmodifiableList(copied);
    }

    public String title() {
      return title;
    }

    public List<DistributionBarV1> bars() {
      return bars;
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
    private final List<String> dayBlockHeaders;
    private final List<DayBlockV1> dayBlocks;
    private final CumulativeChartV1 cumulative;
    private final DistributionV1 distribution;

    public MonthV1(
        ToolbarV1 toolbar,
        boolean percentMode,
        List<CellV1> days,
        List<String> dayBlockHeaders,
        List<DayBlockV1> dayBlocks,
        CumulativeChartV1 cumulative,
        DistributionV1 distribution) {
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
      if (dayBlockHeaders == null || dayBlockHeaders.size() != 6) {
        throw new IllegalArgumentException("month calendar requires six block headers");
      }
      this.dayBlockHeaders = immutableText(dayBlockHeaders, "day block header");
      if (dayBlocks == null || dayBlocks.size() != 6) {
        throw new IllegalArgumentException("month calendar requires six day blocks");
      }
      List<DayBlockV1> copiedBlocks = new ArrayList<DayBlockV1>(6);
      for (DayBlockV1 block : dayBlocks) {
        copiedBlocks.add(Objects.requireNonNull(block, "day block"));
      }
      this.dayBlocks = Collections.unmodifiableList(copiedBlocks);
      this.cumulative = Objects.requireNonNull(cumulative, "cumulative chart");
      this.distribution = Objects.requireNonNull(distribution, "distribution");
    }

    public List<CellV1> days() {
      return days;
    }

    public List<String> dayBlockHeaders() {
      return dayBlockHeaders;
    }

    public List<DayBlockV1> dayBlocks() {
      return dayBlocks;
    }

    public CumulativeChartV1 cumulative() {
      return cumulative;
    }

    public DistributionV1 distribution() {
      return distribution;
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
