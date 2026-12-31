/*
 * 职责：定义账户持仓区的稳定筛选选项、本地化键与动作后缀。
 * 边界：只描述 UI 展示筛选，不计算持仓方向，也不过滤账务快照中的真实持仓集合。
 * 失败语义：未知动作后缀返回 null，调用方不得回退成任意筛选项。
 */
package org.sectorbourse.ui;

/** 账户持仓区“全部 / 多头 / 空头”的唯一声明入口。 */
public enum AccountPositionFilterV1 implements UiLocalizedTabV1 {
  ALL("all", "sxb.ui.account.positions.filter.all", "All"),
  LONG("long", "sxb.ui.account.positions.filter.long", "Long"),
  SHORT("short", "sxb.ui.account.positions.filter.short", "Short");

  private static final UiLocalizedTabSetV1<AccountPositionFilterV1> TABS =
      UiLocalizedTabSetV1.of(values());

  private final String id;
  private final String labelKey;
  private final String fallbackLabel;

  AccountPositionFilterV1(String id, String labelKey, String fallbackLabel) {
    this.id = id;
    this.labelKey = UiResourceKey.require(labelKey);
    this.fallbackLabel = fallbackLabel;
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

  public static UiLocalizedTabSetV1<AccountPositionFilterV1> tabSet() {
    return TABS;
  }

  public static AccountPositionFilterV1 fromId(String id) {
    return TABS.fromIdOrNull(id);
  }
}
