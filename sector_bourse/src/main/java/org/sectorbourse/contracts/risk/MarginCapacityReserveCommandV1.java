/*
 * SXB-FILE-HEADER:BEGIN
 * 文件：MarginCapacityReserveCommandV1.java
 * 模块：org.sectorbourse.contracts.risk
 * 主要类型：MarginCapacityReserveCommandV1
 *
 * 职责：
 *   表示一个不可变的影子保证金容量预占命令，携带账户、订单、标的、金额、账本版本、tick
 *   和稳定 commandId，供 Java 17 适配层构造 ABI10 请求。
 *
 * 边界与不变量：
 *   该 DTO 不读取账本、不计算风险、不预留容量；Rust runtime 必须重新校验标的、generation、
 *   风险快照、账本版本和全部命令身份后才允许发布。
 *
 * 已知风险：
 *   尚未接入生产杠杆订单或 UI；字段一旦公开即构成跨语言类型化命令契约。
 *
 * 最近修改：2026-12-19 15:26:51 +08:00
 * SXB-FILE-HEADER:END
 */
package org.sectorbourse.contracts.risk;

import java.util.Objects;
import org.sectorbourse.contracts.ledger.Money;

/** 一个已做静态校验的影子保证金容量预占命令。 */
public final class MarginCapacityReserveCommandV1 {
  private final String reservationId;
  private final String orderId;
  private final String instrumentId;
  private final Money amount;
  private final long accountLedgerVersion;
  private final long createdTick;
  private final String commandId;

  /**
   * 创建一个预占命令。
   *
   * @param reservationId 预占身份
   * @param orderId 对应订单身份
   * @param instrumentId 标的身份
   * @param amount 严格正金额
   * @param accountLedgerVersion 非负账本版本
   * @param createdTick 非负创建 tick
   * @param commandId 稳定命令身份
   */
  public MarginCapacityReserveCommandV1(
      String reservationId,
      String orderId,
      String instrumentId,
      Money amount,
      long accountLedgerVersion,
      long createdTick,
      String commandId) {
    this.reservationId =
        StockRiskContractText.requireIdentifier(reservationId, "reservationId", 128);
    this.orderId = StockRiskContractText.requireIdentifier(orderId, "orderId", 128);
    this.instrumentId = StockRiskContractText.requireIdentifier(instrumentId, "instrumentId", 128);
    this.amount = requirePositive(amount, "amount");
    this.accountLedgerVersion = requireNonNegative(accountLedgerVersion, "accountLedgerVersion");
    this.createdTick = requireNonNegative(createdTick, "createdTick");
    this.commandId = StockRiskContractText.requireIdentifier(commandId, "commandId", 256);
  }

  /** 返回预占身份。 */
  public String reservationId() {
    return reservationId;
  }

  /** 返回订单身份。 */
  public String orderId() {
    return orderId;
  }

  /** 返回标的身份。 */
  public String instrumentId() {
    return instrumentId;
  }

  /** 返回预占金额。 */
  public Money amount() {
    return amount;
  }

  /** 返回账本版本。 */
  public long accountLedgerVersion() {
    return accountLedgerVersion;
  }

  /** 返回创建 tick。 */
  public long createdTick() {
    return createdTick;
  }

  /** 返回稳定命令身份。 */
  public String commandId() {
    return commandId;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof MarginCapacityReserveCommandV1)) {
      return false;
    }
    MarginCapacityReserveCommandV1 that = (MarginCapacityReserveCommandV1) other;
    return accountLedgerVersion == that.accountLedgerVersion
        && createdTick == that.createdTick
        && reservationId.equals(that.reservationId)
        && orderId.equals(that.orderId)
        && instrumentId.equals(that.instrumentId)
        && amount.equals(that.amount)
        && commandId.equals(that.commandId);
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
        commandId);
  }

  private static Money requirePositive(Money value, String label) {
    Objects.requireNonNull(value, label);
    if (!value.isPositive()) {
      throw new IllegalArgumentException(label + " must be strictly positive");
    }
    return value;
  }

  private static long requireNonNegative(long value, String label) {
    if (value < 0L) {
      throw new IllegalArgumentException(label + " must be non-negative");
    }
    return value;
  }
}
