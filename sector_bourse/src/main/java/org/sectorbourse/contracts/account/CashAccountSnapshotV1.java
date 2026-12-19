// 现金账户快照契约：绑定账本版本与哈希、五个现金桶、同 tick 持仓市值和可提现边界。
// 构造时要求现金守恒、金额非负、可提现不超过自由现金；未发布成交候选不参与该投影。
package org.sectorbourse.contracts.account;

import java.util.Objects;
import org.sectorbourse.contracts.ledger.LedgerPartitionVersion;
import org.sectorbourse.contracts.ledger.Money;

/**
 * 不可变的平台无关现金账户快照。
 *
 * <p>现金、可用现金、预留现金和可提现现金派生自已提交账本；持仓价值使用同一已提交读窗口的 clean mark 计量。总现金不变式为 {@code cash = cashFree +
 * orderReserved}；保证金、负债、 UI 估算或成交候选均不参与此对象。
 */
public final class CashAccountSnapshotV1 {
  private final String accountId;

  private final LedgerPartitionVersion ledgerVersion;

  private final String ledgerHash;

  private final Money cash;

  private final Money cashFree;

  private final Money orderReserved;

  private final Money positionValue;

  private final Money availableToWithdraw;

  /**
   * 创建一个已对账的已提交账户快照。
   *
   * @param accountId 稳定的可见 ASCII 账户标识
   * @param ledgerVersion 已提交的账户分区版本
   * @param ledgerHash 小写 SHA-256 账本哈希
   * @param cash 非负总现金
   * @param cashFree 非负可用现金
   * @param orderReserved 非负预留现金
   * @param positionValue 非负已提交持仓市值
   * @param availableToWithdraw 非负可提现现金，且不大于可用现金
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果货币金额或现金不变式无效
   */
  public CashAccountSnapshotV1(
      String accountId,
      LedgerPartitionVersion ledgerVersion,
      String ledgerHash,
      Money cash,
      Money cashFree,
      Money orderReserved,
      Money positionValue,
      Money availableToWithdraw) {
    this.accountId = AccountContractText.requireIdentifier(accountId, "accountId", 64);
    this.ledgerVersion = Objects.requireNonNull(ledgerVersion, "ledgerVersion");
    this.ledgerHash = AccountContractText.requireSha256(ledgerHash, "ledgerHash");
    this.cash = nonNegative(cash, "cash");
    this.cashFree = nonNegative(cashFree, "cashFree");
    this.orderReserved = nonNegative(orderReserved, "orderReserved");
    this.positionValue = nonNegative(positionValue, "positionValue");
    this.availableToWithdraw = nonNegative(availableToWithdraw, "availableToWithdraw");
    if (!cash.equals(cashFree.plus(orderReserved))) {
      throw new IllegalArgumentException("cash must equal cashFree plus orderReserved");
    }
    if (availableToWithdraw.compareTo(cashFree) > 0) {
      throw new IllegalArgumentException("availableToWithdraw must not exceed cashFree");
    }
  }

  /**
   * 返回账户标识。
   *
   * @return 可见 ASCII 账户 ID
   */
  public String accountId() {
    return accountId;
  }

  /**
   * 返回已提交的账本版本。
   *
   * @return 账户分区版本
   */
  public LedgerPartitionVersion ledgerVersion() {
    return ledgerVersion;
  }

  /**
   * 返回已提交的账本哈希。
   *
   * @return 小写 SHA-256 哈希
   */
  public String ledgerHash() {
    return ledgerHash;
  }

  /**
   * 返回总现金。
   *
   * @return 非负现金
   */
  public Money cash() {
    return cash;
  }

  /**
   * 返回可用现金。
   *
   * @return 非负可用现金
   */
  public Money cashFree() {
    return cashFree;
  }

  /**
   * 返回订单预留现金。
   *
   * @return 非负预留现金
   */
  public Money orderReserved() {
    return orderReserved;
  }

  /**
   * 返回已提交的持仓价值。
   *
   * @return 非负批次价值
   */
  public Money positionValue() {
    return positionValue;
  }

  /**
   * 返回可提现现金。
   *
   * @return 非负可提现现金
   */
  public Money availableToWithdraw() {
    return availableToWithdraw;
  }

  private static Money nonNegative(Money value, String label) {
    Objects.requireNonNull(value, label);
    if (value.isNegative()) {
      throw new IllegalArgumentException(label + " must be non-negative");
    }
    return value;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof CashAccountSnapshotV1)) {
      return false;
    }
    CashAccountSnapshotV1 that = (CashAccountSnapshotV1) other;
    return accountId.equals(that.accountId)
        && ledgerVersion.equals(that.ledgerVersion)
        && ledgerHash.equals(that.ledgerHash)
        && cash.equals(that.cash)
        && cashFree.equals(that.cashFree)
        && orderReserved.equals(that.orderReserved)
        && positionValue.equals(that.positionValue)
        && availableToWithdraw.equals(that.availableToWithdraw);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        accountId,
        ledgerVersion,
        ledgerHash,
        cash,
        cashFree,
        orderReserved,
        positionValue,
        availableToWithdraw);
  }
}
