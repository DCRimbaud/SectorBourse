/*
 * 职责：声明全屏交易日历右栏的选中日期、月度摘要和当日动态三张只读卡。
 * 数据流：Presenter 根据当前选中日和账本日历史格式化，供生产 retained 检查器与预览共用。
 * 不变量：三张卡内容完整；所有比例位于 [0,1]；颜色只使用语义 tone，不携带固定 RGB。
 * 边界：不读取日期时钟、账本或成交数据，不执行动作。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 全屏交易日历右侧详情内容。 */
public final class AccountCalendarInspectorContentV1 {
  /** 通用标签/数值行。 */
  public static final class KeyValueV1 {
    private final String label;
    private final String value;
    private final UiSemanticToneV1 tone;

    public KeyValueV1(String label, String value, UiSemanticToneV1 tone) {
      this.label = requireText(label, "key value label");
      this.value = requireText(value, "key value");
      this.tone = Objects.requireNonNull(tone, "key value tone");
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

  /** 选中日期卡。 */
  public static final class SelectedDayV1 {
    private final String title;
    private final String statusLabel;
    private final UiSemanticToneV1 statusTone;
    private final String dateLine;
    private final String headline;
    private final UiSemanticToneV1 headlineTone;
    private final String subline;
    private final List<KeyValueV1> rows;

    public SelectedDayV1(
        String title,
        String statusLabel,
        UiSemanticToneV1 statusTone,
        String dateLine,
        String headline,
        UiSemanticToneV1 headlineTone,
        String subline,
        List<KeyValueV1> rows) {
      this.title = requireText(title, "selected day title");
      this.statusLabel = requireText(statusLabel, "selected day status");
      this.statusTone = Objects.requireNonNull(statusTone, "selected day status tone");
      this.dateLine = requireText(dateLine, "selected day date");
      this.headline = requireText(headline, "selected day headline");
      this.headlineTone = Objects.requireNonNull(headlineTone, "selected day headline tone");
      this.subline = requireText(subline, "selected day subline");
      this.rows = immutableRows(rows);
    }

    public String title() {
      return title;
    }

    public String statusLabel() {
      return statusLabel;
    }

    public UiSemanticToneV1 statusTone() {
      return statusTone;
    }

    public String dateLine() {
      return dateLine;
    }

    public String headline() {
      return headline;
    }

    public UiSemanticToneV1 headlineTone() {
      return headlineTone;
    }

    public String subline() {
      return subline;
    }

    public List<KeyValueV1> rows() {
      return rows;
    }
  }

  /** 月度摘要卡。 */
  public static final class MonthSummaryV1 {
    private final String title;
    private final String total;
    private final UiSemanticToneV1 totalTone;
    private final String winRateLabel;
    private final String winRateValue;
    private final float winRate;
    private final List<KeyValueV1> rows;

    public MonthSummaryV1(
        String title,
        String total,
        UiSemanticToneV1 totalTone,
        String winRateLabel,
        String winRateValue,
        float winRate,
        List<KeyValueV1> rows) {
      this.title = requireText(title, "month summary title");
      this.total = requireText(total, "month summary total");
      this.totalTone = Objects.requireNonNull(totalTone, "month summary tone");
      this.winRateLabel = requireText(winRateLabel, "win rate label");
      this.winRateValue = requireText(winRateValue, "win rate value");
      if (!Float.isFinite(winRate) || winRate < 0f || winRate > 1f) {
        throw new IllegalArgumentException("win rate must be in [0,1]");
      }
      this.winRate = winRate;
      this.rows = immutableRows(rows);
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

    public String winRateLabel() {
      return winRateLabel;
    }

    public String winRateValue() {
      return winRateValue;
    }

    public float winRate() {
      return winRate;
    }

    public List<KeyValueV1> rows() {
      return rows;
    }
  }

  /** 当日时间线事件。 */
  public static final class EventV1 {
    private final String time;
    private final String description;
    private final String value;
    private final UiSemanticToneV1 tone;

    public EventV1(String time, String description, String value, UiSemanticToneV1 tone) {
      this.time = requireText(time, "event time");
      this.description = requireText(description, "event description");
      this.value = requireText(value, "event value");
      this.tone = Objects.requireNonNull(tone, "event tone");
    }

    public String time() {
      return time;
    }

    public String description() {
      return description;
    }

    public String value() {
      return value;
    }

    public UiSemanticToneV1 tone() {
      return tone;
    }
  }

  /** 当日动态时间线卡。 */
  public static final class DayEventsV1 {
    private final String title;
    private final List<EventV1> events;
    private final String gainLegend;
    private final String lossLegend;

    public DayEventsV1(String title, List<EventV1> events, String gainLegend, String lossLegend) {
      this.title = requireText(title, "day events title");
      List<EventV1> copied = new ArrayList<EventV1>();
      if (events != null) {
        for (EventV1 event : events) {
          copied.add(Objects.requireNonNull(event, "event"));
        }
      }
      this.events = Collections.unmodifiableList(copied);
      this.gainLegend = requireText(gainLegend, "gain legend");
      this.lossLegend = requireText(lossLegend, "loss legend");
    }

    public String title() {
      return title;
    }

    public List<EventV1> events() {
      return events;
    }

    public String gainLegend() {
      return gainLegend;
    }

    public String lossLegend() {
      return lossLegend;
    }
  }

  private final SelectedDayV1 selectedDay;
  private final MonthSummaryV1 monthSummary;
  private final DayEventsV1 dayEvents;

  public AccountCalendarInspectorContentV1(
      SelectedDayV1 selectedDay, MonthSummaryV1 monthSummary, DayEventsV1 dayEvents) {
    this.selectedDay = Objects.requireNonNull(selectedDay, "selected day");
    this.monthSummary = Objects.requireNonNull(monthSummary, "month summary");
    this.dayEvents = Objects.requireNonNull(dayEvents, "day events");
  }

  public SelectedDayV1 selectedDay() {
    return selectedDay;
  }

  public MonthSummaryV1 monthSummary() {
    return monthSummary;
  }

  public DayEventsV1 dayEvents() {
    return dayEvents;
  }

  private static List<KeyValueV1> immutableRows(List<KeyValueV1> source) {
    List<KeyValueV1> copied = new ArrayList<KeyValueV1>();
    if (source != null) {
      for (KeyValueV1 row : source) {
        copied.add(Objects.requireNonNull(row, "key value row"));
      }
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
