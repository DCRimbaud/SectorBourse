/*
 * SXB-FILE-HEADER:BEGIN
 * 文件：MarginCapacitySettleCommandV1.java
 * 模块：org.sectorbourse.contracts.risk
 * 主要类型：MarginCapacitySettleCommandV1
 *
 * 职责：
 *   表示一个不可变的保证金容量结算命令，指定预占身份、消费金额、结算 tick 和稳定 commandId。
 *
 * 边界与不变量：
 *   该类只校验静态范围；消费金额不得超过原预占、tick 不得回退和命令幂等冲突必须由 Rust
 *   journal 权威判定。
 *
 * 已知风险：
 *   尚未接入订单成交、撤单或风险 UI；当前命令只结算影子容量，不改现金或持仓。
 *
 * 最近修改：2026-12-08 00:02:00 +08:00
 * SXB-FILE-HEADER:END
 */
package org.sectorbourse.contracts.risk;

import java.util.Objects;
import org.sectorbourse.contracts.ledger.Money;

/** 一个已做静态校验的影子保证金容量结算命令。 */
public final class MarginCapacitySettleCommandV1 {
  private final String reservationId;
  private final Money consumedAmount;
  private final long settlementTick;
  private final String commandId;

  /**
   * 创建结算命令。
   *
   * @param reservationId 预占身份
   * @param consumedAmount 非负消费金额
   * @param settlementTick 非负结算 tick
   * @param commandId 稳定命令身份
   */
  public MarginCapacitySettleCommandV1(
      String reservationId, Money consumedAmount, long settlementTick, String commandId) {
    this.reservationId =
        StockRiskContractText.requireIdentifier(reservationId, "reservationId", 128);
    Objects.requireNonNull(consumedAmount, "consumedAmount");
    if (consumedAmount.isNegative()) {
      throw new IllegalArgumentException("consumedAmount must be non-negative");
    }
    if (settlementTick < 0L) {
      throw new IllegalArgumentException("settlementTick must be non-negative");
    }
    this.consumedAmount = consumedAmount;
    this.settlementTick = settlementTick;
    this.commandId = StockRiskContractText.requireIdentifier(commandId, "commandId", 256);
  }

  /** 返回预占身份。 */
  public String reservationId() {
    return reservationId;
  }

  /** 返回消费金额。 */
  public Money consumedAmount() {
    return consumedAmount;
  }

  /** 返回结算 tick。 */
  public long settlementTick() {
    return settlementTick;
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
    if (!(other instanceof MarginCapacitySettleCommandV1)) {
      return false;
    }
    MarginCapacitySettleCommandV1 that = (MarginCapacitySettleCommandV1) other;
    return settlementTick == that.settlementTick
        && reservationId.equals(that.reservationId)
        && consumedAmount.equals(that.consumedAmount)
        && commandId.equals(that.commandId);
  }

  @Override
  public int hashCode() {
    return Objects.hash(reservationId, consumedAmount, Long.valueOf(settlementTick), commandId);
  }
}
