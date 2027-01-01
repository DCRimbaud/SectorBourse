/*
 * 职责：保存 Rust 已提交账户按游戏日聚合的日历投影，不在 Java 端重算资金金额。
 * 边界：金额为最小货币单位的有符号增量；游戏日与事件数非负；不可变值对象。
 * 失败语义：非法游戏日或负事件数在构造时拒绝。
 */
package org.sectorbourse.contracts.runtime;

/**
 * 单个游戏日的总资产损益与事件明细。
 *
 * <p>{@link #netPnlMinorDelta()} 是当日日终总资产相对前一日的变动并剔除外部转入转出，包含持仓浮动盈亏；
 * 已实现盈亏、股息与费用字段只用于解释当日账本事件，不再相加得到净额。
 */
public final class AccountDailyHistoryEntryV1 {
  private final long gameDay;
  private final long realizedPnlMinorDelta;
  private final long dividendIncomeMinorDelta;
  private final long expenseMinorDelta;
  private final long netPnlMinorDelta;
  private final long eventCount;

  public AccountDailyHistoryEntryV1(
      long gameDay,
      long realizedPnlMinorDelta,
      long dividendIncomeMinorDelta,
      long expenseMinorDelta,
      long netPnlMinorDelta,
      long eventCount) {
    if (gameDay < 0L) {
      throw new IllegalArgumentException("gameDay must be non-negative");
    }
    if (eventCount < 0L) {
      throw new IllegalArgumentException("eventCount must be non-negative");
    }
    this.gameDay = gameDay;
    this.realizedPnlMinorDelta = realizedPnlMinorDelta;
    this.dividendIncomeMinorDelta = dividendIncomeMinorDelta;
    this.expenseMinorDelta = expenseMinorDelta;
    this.netPnlMinorDelta = netPnlMinorDelta;
    this.eventCount = eventCount;
  }

  public long gameDay() {
    return gameDay;
  }

  public long realizedPnlMinorDelta() {
    return realizedPnlMinorDelta;
  }

  public long dividendIncomeMinorDelta() {
    return dividendIncomeMinorDelta;
  }

  public long expenseMinorDelta() {
    return expenseMinorDelta;
  }

  public long netPnlMinorDelta() {
    return netPnlMinorDelta;
  }

  public long eventCount() {
    return eventCount;
  }
}
