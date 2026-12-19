// 现金订单所有者保留的不可变已提交成交证明，绑定成交命令、可选 tick 命令与已提交结算事务。
// 记录成交后的乐观订单版本（严格为正）、订单状态、持仓批次版本（非负）与成交后批次列表；列表深拷贝为不可变集合。
// 用于恢复与审计时精确复现该笔成交对订单与持仓的影响。

package org.sectorbourse.contracts.runtime;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.order.CashFillExecutionCommandV1;
import org.sectorbourse.contracts.order.CashTradingTickCommandV1;
import org.sectorbourse.contracts.order.OrderStatus;

/** 由现金订单所有者保留的不可变已提交成交证明。 */
public final class RuntimeOrderFillEvidenceV1 {
  private final CashFillExecutionCommandV1 command;
  private final CashTradingTickCommandV1 tickCommand;
  private final LedgerTransaction transaction;
  private final long resultingOrderVersion;
  private final OrderStatus resultingOrderStatus;
  private final long resultingLotVersion;
  private final List<PositionLotV1> resultingLots;

  /**
   * 创建一个完整的订单成交证明。
   *
   * @param command 确切的已接受成交命令
   * @param tickCommand 产生该成交的可选公开 tick 命令
   * @param transaction 确切的已提交结算事务
   * @param resultingOrderVersion 产生的乐观订单版本
   * @param resultingOrderStatus 产生的订单状态
   * @param resultingLotVersion 产生的持仓批次版本
   * @param resultingLots 确切的成交后批次列表
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果版本无效
   */
  public RuntimeOrderFillEvidenceV1(
      CashFillExecutionCommandV1 command,
      CashTradingTickCommandV1 tickCommand,
      LedgerTransaction transaction,
      long resultingOrderVersion,
      OrderStatus resultingOrderStatus,
      long resultingLotVersion,
      List<PositionLotV1> resultingLots) {
    this.command = Objects.requireNonNull(command, "command");
    this.tickCommand = tickCommand;
    this.transaction = Objects.requireNonNull(transaction, "transaction");
    if (resultingOrderVersion <= 0L || resultingLotVersion < 0L) {
      throw new IllegalArgumentException("fill result versions are invalid");
    }
    this.resultingOrderVersion = resultingOrderVersion;
    this.resultingOrderStatus = Objects.requireNonNull(resultingOrderStatus, "status");
    this.resultingLotVersion = resultingLotVersion;
    Objects.requireNonNull(resultingLots, "resultingLots");
    List<PositionLotV1> copied = new ArrayList<PositionLotV1>(resultingLots.size());
    for (PositionLotV1 lot : resultingLots) {
      copied.add(Objects.requireNonNull(lot, "lot"));
    }
    this.resultingLots = Collections.unmodifiableList(copied);
  }

  /**
   * 返回确切的已接受成交命令。
   *
   * @return 不可变成交命令
   */
  public CashFillExecutionCommandV1 command() {
    return command;
  }

  /**
   * 返回产生该成交的可选公开 tick 命令。
   *
   * @return 可选的不可变 tick 命令
   */
  public java.util.Optional<CashTradingTickCommandV1> tickCommand() {
    return java.util.Optional.ofNullable(tickCommand);
  }

  /**
   * 返回确切的已提交结算事务。
   *
   * @return 不可变账本事务
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "LedgerTransaction is immutable and defensively exposes its postings.")
  public LedgerTransaction transaction() {
    return transaction;
  }

  /**
   * 返回产生的乐观订单版本。
   *
   * @return 严格为正的订单版本
   */
  public long resultingOrderVersion() {
    return resultingOrderVersion;
  }

  /**
   * 返回产生的订单生命周期状态。
   *
   * @return 产生的状态
   */
  public OrderStatus resultingOrderStatus() {
    return resultingOrderStatus;
  }

  /**
   * 返回产生的持仓批次版本。
   *
   * @return 非负的批次版本
   */
  public long resultingLotVersion() {
    return resultingLotVersion;
  }

  /**
   * 返回确切的成交后批次列表。
   *
   * @return 不可变批次列表
   */
  public List<PositionLotV1> resultingLots() {
    return resultingLots;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof RuntimeOrderFillEvidenceV1)) {
      return false;
    }
    RuntimeOrderFillEvidenceV1 that = (RuntimeOrderFillEvidenceV1) other;
    return resultingOrderVersion == that.resultingOrderVersion
        && resultingLotVersion == that.resultingLotVersion
        && resultingOrderStatus == that.resultingOrderStatus
        && command.equals(that.command)
        && Objects.equals(tickCommand, that.tickCommand)
        && transaction.equals(that.transaction)
        && resultingLots.equals(that.resultingLots);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        command,
        tickCommand,
        transaction,
        resultingOrderVersion,
        resultingOrderStatus,
        resultingLotVersion,
        resultingLots);
  }
}
