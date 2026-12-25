/* 职责：承载 Rust 已校验并规范投影的一笔已提交账本流水只读 DTO。 */
package org.sectorbourse.contracts.runtime;

import java.util.Objects;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;

/** 一笔已提交账本交易的窄化只读流水。 */
public final class AccountLedgerEventV1 {
  private final String eventId;
  private final LedgerTransactionKind kind;
  private final long gameDay;
  private final long transactionTick;
  private final String instrumentId;
  private final Long quantityUnits;
  private final long cashMinorDelta;
  private final long cashFreeMinorDelta;
  private final long marginLoanMinorDelta;
  private final long debtMinorDelta;
  private final long realizedPnlMinorDelta;
  private final long dividendIncomeMinorDelta;
  private final long expenseMinorDelta;

  /**
   * 创建一笔已验证的账户流水投影。
   *
   * @param eventId 内部稳定事件身份
   * @param kind 已提交交易种类
   * @param gameDay 游戏日
   * @param transactionTick 当前游戏日 local tick
   * @param instrumentId 可选唯一关联标的
   * @param quantityUnits 可选唯一关联数量
   * @param cashMinorDelta 全部现金桶合计增量
   * @param cashFreeMinorDelta 可用现金增量
   * @param marginLoanMinorDelta 保证金借款负债增量
   * @param debtMinorDelta 无担保债务增量
   * @param realizedPnlMinorDelta 已实现盈亏增量
   * @param dividendIncomeMinorDelta 股息收入增量
   * @param expenseMinorDelta 费用增量
   */
  public AccountLedgerEventV1(
      String eventId,
      LedgerTransactionKind kind,
      long gameDay,
      long transactionTick,
      String instrumentId,
      Long quantityUnits,
      long cashMinorDelta,
      long cashFreeMinorDelta,
      long marginLoanMinorDelta,
      long debtMinorDelta,
      long realizedPnlMinorDelta,
      long dividendIncomeMinorDelta,
      long expenseMinorDelta) {
    this.eventId = Objects.requireNonNull(eventId, "eventId");
    this.kind = Objects.requireNonNull(kind, "kind");
    this.gameDay = gameDay;
    this.transactionTick = transactionTick;
    this.instrumentId = instrumentId;
    this.quantityUnits = quantityUnits;
    this.cashMinorDelta = cashMinorDelta;
    this.cashFreeMinorDelta = cashFreeMinorDelta;
    this.marginLoanMinorDelta = marginLoanMinorDelta;
    this.debtMinorDelta = debtMinorDelta;
    this.realizedPnlMinorDelta = realizedPnlMinorDelta;
    this.dividendIncomeMinorDelta = dividendIncomeMinorDelta;
    this.expenseMinorDelta = expenseMinorDelta;
  }

  /** 返回仅用于稳定排序和去重的内部事件身份。 */
  public String eventId() {
    return eventId;
  }

  /** 返回已提交交易种类。 */
  public LedgerTransactionKind kind() {
    return kind;
  }

  /** 返回游戏日。 */
  public long gameDay() {
    return gameDay;
  }

  /** 返回当前游戏日 local tick。 */
  public long transactionTick() {
    return transactionTick;
  }

  /** 返回可选唯一关联标的。 */
  public String instrumentId() {
    return instrumentId;
  }

  /** 返回可选唯一关联数量。 */
  public Long quantityUnits() {
    return quantityUnits;
  }

  /** 返回全部现金桶合计增量。 */
  public long cashMinorDelta() {
    return cashMinorDelta;
  }

  /** 返回可用现金增量。 */
  public long cashFreeMinorDelta() {
    return cashFreeMinorDelta;
  }

  /** 返回保证金借款负债增量。 */
  public long marginLoanMinorDelta() {
    return marginLoanMinorDelta;
  }

  /** 返回无担保债务增量。 */
  public long debtMinorDelta() {
    return debtMinorDelta;
  }

  /** 返回已实现盈亏增量。 */
  public long realizedPnlMinorDelta() {
    return realizedPnlMinorDelta;
  }

  /** 返回股息收入增量。 */
  public long dividendIncomeMinorDelta() {
    return dividendIncomeMinorDelta;
  }

  /** 返回费用增量。 */
  public long expenseMinorDelta() {
    return expenseMinorDelta;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof AccountLedgerEventV1)) {
      return false;
    }
    AccountLedgerEventV1 that = (AccountLedgerEventV1) other;
    return gameDay == that.gameDay
        && transactionTick == that.transactionTick
        && cashMinorDelta == that.cashMinorDelta
        && cashFreeMinorDelta == that.cashFreeMinorDelta
        && marginLoanMinorDelta == that.marginLoanMinorDelta
        && debtMinorDelta == that.debtMinorDelta
        && realizedPnlMinorDelta == that.realizedPnlMinorDelta
        && dividendIncomeMinorDelta == that.dividendIncomeMinorDelta
        && expenseMinorDelta == that.expenseMinorDelta
        && eventId.equals(that.eventId)
        && kind == that.kind
        && Objects.equals(instrumentId, that.instrumentId)
        && Objects.equals(quantityUnits, that.quantityUnits);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        eventId,
        kind,
        Long.valueOf(gameDay),
        Long.valueOf(transactionTick),
        instrumentId,
        quantityUnits,
        Long.valueOf(cashMinorDelta),
        Long.valueOf(cashFreeMinorDelta),
        Long.valueOf(marginLoanMinorDelta),
        Long.valueOf(debtMinorDelta),
        Long.valueOf(realizedPnlMinorDelta),
        Long.valueOf(dividendIncomeMinorDelta),
        Long.valueOf(expenseMinorDelta));
  }
}
