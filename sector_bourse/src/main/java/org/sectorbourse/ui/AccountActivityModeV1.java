/*
 * 职责：定义账户活动托盘的稳定页签顺序、本地化文案、分页语义和行容量策略。
 * 边界：只描述账户活动 UI 的展示模式，不保存页码、日历窗口、账本数据或业务规则。
 * 失败语义：未知标识不恢复任何模式；非法行容量在请求时立即拒绝，不静默截断。
 */
package org.sectorbourse.ui;

import java.util.List;

/** 账户账本、日历、成交与风险事件共用的单一页签描述入口。 */
public enum AccountActivityModeV1 implements UiLocalizedTabV1 {
  LEDGER("ledger", "sxb.ui.account.activity.ledger", "LEDGER", true, false, 40),
  CALENDAR("calendar", "sxb.ui.account.activity.calendar", "CALENDAR", false, false, 1),
  FILLS("fills", "sxb.ui.account.activity.fills", "FILLS", true, true, 0),
  RISK("risk", "sxb.ui.account.activity.risk", "RISK EVENTS", true, false, 8);

  private static final UiLocalizedTabSetV1<AccountActivityModeV1> TABS =
      UiLocalizedTabSetV1.of(values());

  private final String id;
  private final String labelKey;
  private final String fallbackLabel;
  private final boolean paged;
  private final boolean visibleFillLimit;
  private final int fixedRowLimit;

  AccountActivityModeV1(
      String id,
      String labelKey,
      String fallbackLabel,
      boolean paged,
      boolean visibleFillLimit,
      int fixedRowLimit) {
    this.id = id == null ? "" : id.trim();
    this.labelKey = UiResourceKey.require(labelKey);
    this.fallbackLabel = fallbackLabel;
    this.paged = paged;
    this.visibleFillLimit = visibleFillLimit;
    this.fixedRowLimit = fixedRowLimit;
  }

  @Override
  public String id() {
    return id;
  }

  @Override
  public String labelKey() {
    return labelKey;
  }

  @Override
  public String fallbackLabel() {
    return fallbackLabel;
  }

  /** 返回该模式是否使用通用活动页码与页脚。 */
  public boolean paged() {
    return paged;
  }

  /**
   * 返回当前模式允许进入单页窗口的最大行数。
   *
   * <p>成交模式直接消费终端显示设置中的可见成交上限；其余模式使用固定展示行数。该值只限制单页
   * retained 行数，数据集合仍由 Rust 权威投影完整提供并通过分页可达。
   */
  public int maximumRows(int configuredVisibleFillLimit) {
    if (visibleFillLimit) {
      if (configuredVisibleFillLimit <= 0) {
        throw new IllegalArgumentException("visible fill limit must be positive");
      }
      return configuredVisibleFillLimit;
    }
    return fixedRowLimit;
  }

  /** 返回固定页签顺序；Presenter 不得另建数组改变顺序。 */
  public static List<AccountActivityModeV1> ordered() {
    return TABS.tabs();
  }

  public int index() {
    return TABS.selectedIndex(this);
  }

  /** 从稳定动作后缀恢复模式；未知后缀返回 {@code null}。 */
  public static AccountActivityModeV1 fromId(String id) {
    return TABS.fromIdOrNull(id);
  }

  public static UiLocalizedTabSetV1<AccountActivityModeV1> tabSet() {
    return TABS;
  }
}
