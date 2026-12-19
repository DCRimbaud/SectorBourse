/*
 * SXB-FILE-HEADER:BEGIN
 * 文件：MarginCapacityEntryV1.java
 * 模块：org.sectorbourse.contracts.risk
 * 主要类型：MarginCapacityEntryV1
 *
 * 职责：
 *   表示一个订单在影子保证金容量 journal 中的不可变预占快照，保存原金额、账户账本版本、
 *   创建与结算 tick、消费和释放金额及命令幂等身份。
 *
 * 边界与不变量：
 *   活动条目不得携带结算字段；终态条目必须恰好结算一次并保存与状态一致的消费、释放金额。
 *   该类只读，不预留容量、不消费资金，也不替代 Rust journal 的组装与命令校验。
 *
 * 已知风险：
 *   该 DTO 已通过 ABI10 margin reserve/settle 和 live snapshot 暴露，但尚未接入生产订单或
 *   风险 UI；字段一旦进入持久化即构成跨语言 wire 契约。
 *
 * 最近修改：2026-12-08 00:02:00 +08:00
 * SXB-FILE-HEADER:END
 */
package org.sectorbourse.contracts.risk;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.contracts.ledger.Money;

/** 一个不可变的影子保证金容量预占快照。 */
public final class MarginCapacityEntryV1 {
  private final String reservationId;
  private final String orderId;
  private final String instrumentId;
  private final Money amount;
  private final long accountLedgerVersion;
  private final long createdTick;
  private final MarginCapacityEntryStatusV1 status;
  private final Money consumedAmount;
  private final Money releasedAmount;
  private final Long settlementTick;
  private final long version;
  private final String reserveCommandId;
  private final String settleCommandId;

  /**
   * 创建一个经过状态闭合校验的容量预占条目。
   *
   * @param reservationId 稳定预占身份
   * @param orderId 对应订单身份
   * @param instrumentId 标的身份
   * @param amount 原预占金额
   * @param accountLedgerVersion 提交时的账户账本版本
   * @param createdTick 预占创建 tick
   * @param status 当前生命周期状态
   * @param consumedAmount 已消费金额
   * @param releasedAmount 已释放金额
   * @param settlementTick 可选的终态结算 tick
   * @param version 条目版本
   * @param reserveCommandId 原预占命令身份
   * @param settleCommandId 可选的结算命令身份
   * @throws IllegalArgumentException 身份、金额或状态耦合无效时抛出
   */
  public MarginCapacityEntryV1(
      String reservationId,
      String orderId,
      String instrumentId,
      Money amount,
      long accountLedgerVersion,
      long createdTick,
      MarginCapacityEntryStatusV1 status,
      Money consumedAmount,
      Money releasedAmount,
      Long settlementTick,
      long version,
      String reserveCommandId,
      String settleCommandId) {
    this.reservationId =
        StockRiskContractText.requireIdentifier(reservationId, "reservationId", 128);
    this.orderId = StockRiskContractText.requireIdentifier(orderId, "orderId", 128);
    this.instrumentId = StockRiskContractText.requireIdentifier(instrumentId, "instrumentId", 128);
    this.amount = requirePositive(amount, "amount");
    this.accountLedgerVersion = requireNonNegative(accountLedgerVersion, "accountLedgerVersion");
    this.createdTick = requireNonNegative(createdTick, "createdTick");
    this.status = Objects.requireNonNull(status, "status");
    this.consumedAmount = requireNonNegative(consumedAmount, "consumedAmount");
    this.releasedAmount = requireNonNegative(releasedAmount, "releasedAmount");
    this.settlementTick = requireOptionalNonNegative(settlementTick, "settlementTick");
    this.version = requireNonNegative(version, "version");
    this.reserveCommandId =
        StockRiskContractText.requireIdentifier(reserveCommandId, "reserveCommandId", 256);
    this.settleCommandId =
        settleCommandId == null
            ? null
            : StockRiskContractText.requireIdentifier(settleCommandId, "settleCommandId", 256);
    validateLifecycle();
  }

  /**
   * 返回预占身份。
   *
   * @return 稳定 reservation id
   */
  public String reservationId() {
    return reservationId;
  }

  /**
   * 返回对应订单身份。
   *
   * @return 稳定 order id
   */
  public String orderId() {
    return orderId;
  }

  /**
   * 返回标的身份。
   *
   * @return 稳定 instrument id
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回原预占金额。
   *
   * @return 正金额
   */
  public Money amount() {
    return amount;
  }

  /**
   * 返回提交时的账户账本版本。
   *
   * @return 非负账本版本
   */
  public long accountLedgerVersion() {
    return accountLedgerVersion;
  }

  /**
   * 返回预占创建 tick。
   *
   * @return 非负 tick
   */
  public long createdTick() {
    return createdTick;
  }

  /**
   * 返回生命周期状态。
   *
   * @return 稳定状态
   */
  public MarginCapacityEntryStatusV1 status() {
    return status;
  }

  /**
   * 返回已消费金额。
   *
   * @return 非负金额
   */
  public Money consumedAmount() {
    return consumedAmount;
  }

  /**
   * 返回已释放金额。
   *
   * @return 非负金额
   */
  public Money releasedAmount() {
    return releasedAmount;
  }

  /**
   * 返回可选的结算 tick。
   *
   * @return 活动条目为空，终态条目有值
   */
  public OptionalLong settlementTick() {
    return settlementTick == null
        ? OptionalLong.empty()
        : OptionalLong.of(settlementTick.longValue());
  }

  /**
   * 返回条目版本。
   *
   * @return 活动条目为零，终态条目为一
   */
  public long version() {
    return version;
  }

  /**
   * 返回原预占命令身份。
   *
   * @return 稳定 command id
   */
  public String reserveCommandId() {
    return reserveCommandId;
  }

  /**
   * 返回可选的结算命令身份。
   *
   * @return 活动条目为空，终态条目有值
   */
  public Optional<String> settleCommandId() {
    return Optional.ofNullable(settleCommandId);
  }

  /**
   * 判断条目是否仍占用影子容量。
   *
   * @return 活动条目为 {@code true}
   */
  public boolean isHeld() {
    return status == MarginCapacityEntryStatusV1.HELD;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof MarginCapacityEntryV1)) {
      return false;
    }
    MarginCapacityEntryV1 that = (MarginCapacityEntryV1) other;
    return accountLedgerVersion == that.accountLedgerVersion
        && createdTick == that.createdTick
        && version == that.version
        && reservationId.equals(that.reservationId)
        && orderId.equals(that.orderId)
        && instrumentId.equals(that.instrumentId)
        && amount.equals(that.amount)
        && status == that.status
        && consumedAmount.equals(that.consumedAmount)
        && releasedAmount.equals(that.releasedAmount)
        && Objects.equals(settlementTick, that.settlementTick)
        && reserveCommandId.equals(that.reserveCommandId)
        && Objects.equals(settleCommandId, that.settleCommandId);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        reservationId,
        orderId,
        instrumentId,
        amount,
        Long.valueOf(accountLedgerVersion),
        Long.valueOf(createdTick),
        status,
        consumedAmount,
        releasedAmount,
        settlementTick,
        Long.valueOf(version),
        reserveCommandId,
        settleCommandId);
  }

  private void validateLifecycle() {
    switch (status) {
      case HELD:
        requireHeldState();
        return;
      case RELEASED:
        requireReleasedState();
        return;
      case CONSUMED:
        requireConsumedState();
        return;
      default:
        throw new IllegalStateException("unsupported margin capacity entry status");
    }
  }

  private void requireHeldState() {
    if (version != 0L
        || !consumedAmount.isZero()
        || releasedAmount.compareTo(amount) >= 0
        || settlementTick != null
        || settleCommandId != null) {
      throw new IllegalArgumentException("held entry has invalid lifecycle fields");
    }
  }

  private void requireReleasedState() {
    if (version != 1L
        || !consumedAmount.isZero()
        || !releasedAmount.equals(amount)
        || settleCommandId == null
        || !settlementTickPresentAndOrdered()) {
      throw new IllegalArgumentException("released entry has inconsistent terminal fields");
    }
  }

  private void requireConsumedState() {
    long expectedReleased;
    try {
      expectedReleased = Math.subtractExact(amount.minorUnits(), consumedAmount.minorUnits());
    } catch (ArithmeticException exception) {
      throw new IllegalArgumentException("consumed amount exceeds reserved amount", exception);
    }
    if (version != 1L
        || !consumedAmount.isPositive()
        || expectedReleased < 0L
        || releasedAmount.minorUnits() != expectedReleased
        || settleCommandId == null
        || !settlementTickPresentAndOrdered()) {
      throw new IllegalArgumentException("consumed entry has inconsistent terminal fields");
    }
  }

  private boolean settlementTickPresentAndOrdered() {
    return settlementTick != null && settlementTick.longValue() >= createdTick;
  }

  private static Money requirePositive(Money value, String label) {
    Objects.requireNonNull(value, label);
    if (!value.isPositive()) {
      throw new IllegalArgumentException(label + " must be positive");
    }
    return value;
  }

  private static Money requireNonNegative(Money value, String label) {
    Objects.requireNonNull(value, label);
    if (value.isNegative()) {
      throw new IllegalArgumentException(label + " must be non-negative");
    }
    return value;
  }

  private static long requireNonNegative(long value, String label) {
    if (value < 0L) {
      throw new IllegalArgumentException(label + " must be non-negative");
    }
    return value;
  }

  private static Long requireOptionalNonNegative(Long value, String label) {
    if (value == null) {
      return null;
    }
    requireNonNegative(value.longValue(), label);
    return value;
  }
}
