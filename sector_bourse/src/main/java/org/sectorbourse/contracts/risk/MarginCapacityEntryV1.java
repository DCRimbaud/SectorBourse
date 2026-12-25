/*
 * 职责：承载 Rust 保证金容量 journal 条目的不可变快照 DTO。
 * 边界：Java 只保存字段；生命周期耦合、消费与释放金额闭合由 Rust journal 校验。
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
   * 承载 Rust journal 已投影的容量预占条目字段。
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
    this.reservationId = Objects.requireNonNull(reservationId, "reservationId");
    this.orderId = Objects.requireNonNull(orderId, "orderId");
    this.instrumentId = Objects.requireNonNull(instrumentId, "instrumentId");
    this.amount = Objects.requireNonNull(amount, "amount");
    this.accountLedgerVersion = accountLedgerVersion;
    this.createdTick = createdTick;
    this.status = Objects.requireNonNull(status, "status");
    this.consumedAmount = Objects.requireNonNull(consumedAmount, "consumedAmount");
    this.releasedAmount = Objects.requireNonNull(releasedAmount, "releasedAmount");
    this.settlementTick = settlementTick;
    this.version = version;
    this.reserveCommandId = Objects.requireNonNull(reserveCommandId, "reserveCommandId");
    this.settleCommandId = settleCommandId;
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
}
