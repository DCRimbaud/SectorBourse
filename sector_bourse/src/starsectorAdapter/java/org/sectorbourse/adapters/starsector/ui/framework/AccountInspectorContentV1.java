/*
 * 职责：声明账户页右侧“资金划转、交易日历、结算待办”三块 retained 卡片内容。
 * 输入/输出：Presenter/预览提供输入规格、日历格、待办行和动作，输出给 AccountInspectorViewV1。
 * 不变量：划转输入唯一；日历固定 30 格；所有按钮动作非空；百分比和金额均为已格式化文本。
 * 边界：不访问钱包、账本或市场模型，不执行交易，不绘制像素。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 账户右侧检查器的声明式内容。 */
public final class AccountInspectorContentV1 {
  /** 检查器内部按钮；携带主题语义色，而不复用旧只读表格动作模型。 */
  public static final class ActionV1 {
    private final String id;
    private final String label;
    private final boolean enabled;
    private final boolean selected;
    private final ReadOnlyDataContentV1.ToneV1 tone;
    private final Runnable activation;

    public ActionV1(
        String id,
        String label,
        boolean enabled,
        boolean selected,
        ReadOnlyDataContentV1.ToneV1 tone,
        Runnable activation) {
      this.id = requireText(id, "action id");
      this.label = requireText(label, "action label");
      this.enabled = enabled;
      this.selected = selected;
      this.tone = Objects.requireNonNull(tone, "action tone");
      this.activation = Objects.requireNonNull(activation, "action activation");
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

    public ReadOnlyDataContentV1.ToneV1 tone() {
      return tone;
    }

    public Runnable activation() {
      return activation;
    }
  }

  /** 资金划转卡片。 */
  public static final class TransferV1 {
    private final String title;
    private final String availableLabel;
    private final String availableValue;
    private final String amountSuffix;
    private final TradingFormContentV1.TextInputSpecV1 amountInput;
    private final List<ActionV1> presets;
    private final ActionV1 depositAction;
    private final ActionV1 withdrawAction;

    public TransferV1(
        String title,
        String availableLabel,
        String availableValue,
        String amountSuffix,
        TradingFormContentV1.TextInputSpecV1 amountInput,
        List<ActionV1> presets,
        ActionV1 depositAction,
        ActionV1 withdrawAction) {
      this.title = requireText(title, "transfer title");
      this.availableLabel = requireText(availableLabel, "available label");
      this.availableValue = requireText(availableValue, "available value");
      this.amountSuffix = optionalText(amountSuffix);
      this.amountInput = Objects.requireNonNull(amountInput, "amount input");
      if (presets == null || presets.isEmpty()) {
        throw new IllegalArgumentException("transfer presets must not be empty");
      }
      List<ActionV1> copied = new ArrayList<ActionV1>(presets.size());
      for (ActionV1 action : presets) {
        copied.add(Objects.requireNonNull(action, "preset action"));
      }
      this.presets = Collections.unmodifiableList(copied);
      this.depositAction = Objects.requireNonNull(depositAction, "deposit action");
      this.withdrawAction = Objects.requireNonNull(withdrawAction, "withdraw action");
    }

    public String title() {
      return title;
    }

    public String availableLabel() {
      return availableLabel;
    }

    public String availableValue() {
      return availableValue;
    }

    public String amountSuffix() {
      return amountSuffix;
    }

    public TradingFormContentV1.TextInputSpecV1 amountInput() {
      return amountInput;
    }

    public List<ActionV1> presets() {
      return presets;
    }

    public ActionV1 depositAction() {
      return depositAction;
    }

    public ActionV1 withdrawAction() {
      return withdrawAction;
    }
  }

  /** 交易日历卡片；日期格由既有 CalendarDayV1 复用。 */
  public static final class NoticeV1 {
    private final String date;
    private final String title;
    private final String detail;
    private final UiSemanticToneV1 tone;

    public NoticeV1(String date, String title, String detail, UiSemanticToneV1 tone) {
      this.date = requireText(date, "notice date");
      this.title = requireText(title, "notice title");
      this.detail = requireText(detail, "notice detail");
      this.tone = Objects.requireNonNull(tone, "notice tone");
    }

    public String date() {
      return date;
    }

    public String title() {
      return title;
    }

    public String detail() {
      return detail;
    }

    public UiSemanticToneV1 tone() {
      return tone;
    }
  }

  /** 账户右侧紧凑月历及其当前月份展示状态。 */
  public static final class CalendarV1 {
    private final String title;
    private final String month;
    private final UiSemanticToneV1 monthTone;
    private final List<ReadOnlyDataContentV1.CalendarDayV1> days;
    private final List<NoticeV1> notices;
    private final String firstNote;
    private final String secondNote;
    private final ActionV1 openAction;

    public CalendarV1(
        String title,
        String month,
        UiSemanticToneV1 monthTone,
        List<ReadOnlyDataContentV1.CalendarDayV1> days,
        List<NoticeV1> notices,
        ActionV1 openAction) {
      this.title = requireText(title, "calendar title");
      this.month = requireText(month, "calendar month");
      this.monthTone = Objects.requireNonNull(monthTone, "calendar month tone");
      if (days == null || days.size() != 30) {
        throw new IllegalArgumentException("account inspector calendar requires 30 days");
      }
      List<ReadOnlyDataContentV1.CalendarDayV1> copied =
          new ArrayList<ReadOnlyDataContentV1.CalendarDayV1>(30);
      for (int index = 0; index < days.size(); index++) {
        ReadOnlyDataContentV1.CalendarDayV1 day =
            Objects.requireNonNull(days.get(index), "calendar day");
        if (day.dayOfMonth() != index + 1) {
          throw new IllegalArgumentException("calendar days must be ordered 1..30");
        }
        copied.add(day);
      }
      this.days = Collections.unmodifiableList(copied);
      List<NoticeV1> copiedNotices = new ArrayList<NoticeV1>();
      if (notices != null) {
        for (NoticeV1 notice : notices) {
          copiedNotices.add(Objects.requireNonNull(notice, "calendar notice"));
        }
      }
      this.notices = Collections.unmodifiableList(copiedNotices);
      this.firstNote = copiedNotices.isEmpty() ? "" : copiedNotices.get(0).title();
      this.secondNote = copiedNotices.size() < 2 ? "" : copiedNotices.get(1).title();
      this.openAction = Objects.requireNonNull(openAction, "open calendar action");
    }

    public String title() {
      return title;
    }

    public String month() {
      return month;
    }

    public UiSemanticToneV1 monthTone() {
      return monthTone;
    }

    public List<ReadOnlyDataContentV1.CalendarDayV1> days() {
      return days;
    }

    public List<NoticeV1> notices() {
      return notices;
    }

    public String firstNote() {
      return firstNote;
    }

    public String secondNote() {
      return secondNote;
    }

    public ActionV1 openAction() {
      return openAction;
    }
  }

  /** 结算待办卡片。 */
  public static final class ObligationsV1 {
    private final String title;
    private final List<UiProgressPanelContentV1.RowV1> rows;
    private final ActionV1 action;

    public ObligationsV1(String title, List<UiProgressPanelContentV1.RowV1> rows, ActionV1 action) {
      this.title = requireText(title, "obligations title");
      if (rows == null || rows.isEmpty()) {
        throw new IllegalArgumentException("obligations rows must not be empty");
      }
      List<UiProgressPanelContentV1.RowV1> copied =
          new ArrayList<UiProgressPanelContentV1.RowV1>(rows.size());
      for (UiProgressPanelContentV1.RowV1 row : rows) {
        copied.add(Objects.requireNonNull(row, "obligation row"));
      }
      this.rows = Collections.unmodifiableList(copied);
      this.action = Objects.requireNonNull(action, "obligations action");
    }

    public String title() {
      return title;
    }

    public List<UiProgressPanelContentV1.RowV1> rows() {
      return rows;
    }

    public ActionV1 action() {
      return action;
    }
  }

  private final TransferV1 transfer;
  private final CalendarV1 calendar;
  private final ObligationsV1 obligations;

  public AccountInspectorContentV1(
      TransferV1 transfer, CalendarV1 calendar, ObligationsV1 obligations) {
    this.transfer = Objects.requireNonNull(transfer, "transfer");
    this.calendar = Objects.requireNonNull(calendar, "calendar");
    this.obligations = Objects.requireNonNull(obligations, "obligations");
  }

  public TransferV1 transfer() {
    return transfer;
  }

  public CalendarV1 calendar() {
    return calendar;
  }

  public ObligationsV1 obligations() {
    return obligations;
  }

  private static String optionalText(String value) {
    return value == null ? "" : value.trim();
  }

  private static String requireText(String value, String label) {
    String checked = optionalText(value);
    if (checked.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be blank");
    }
    return checked;
  }
}
