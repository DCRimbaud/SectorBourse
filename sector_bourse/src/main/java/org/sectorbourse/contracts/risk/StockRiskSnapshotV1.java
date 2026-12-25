/*
 * 职责：承载 Rust 风险评估输出的封闭账户风险快照 DTO。
 * 边界：Java 只保存 Rust 已闭合的合计、状态、持仓顺序与动作标志，不重新聚合或推导状态。
 */
package org.sectorbourse.contracts.risk;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import org.sectorbourse.contracts.ledger.Money;

/**
 * 一次股票风险评估的封闭结果。
 *
 * <p>合计、状态、持仓顺序与动作标志由 Rust 风险评估输出；Java 只保留不可变副本，供 UI、清算规划、持久化证据和确定性重放读取。
 */
public final class StockRiskSnapshotV1 {
  private final String accountId;
  private final StockRiskPolicyV1 policy;
  private final long asOfTick;
  private final Money cash;
  private final Money cashFree;
  private final Money cashReservedOrder;
  private final Money cashRestrictedShort;
  private final Money cashSettlementHoldback;
  private final Money cashPayableReserve;
  private final Money loan;
  private final Money debt;
  private final Money payable;
  private final Money longRiskValue;
  private final Money shortRiskValue;
  private final Money grossExposure;
  private final Money netExposure;
  private final Money marginEquity;
  private final Money initialMargin;
  private final Money maintenanceMargin;
  private final Money warningMargin;
  private final Money liquidationMargin;
  private final boolean explicitMarginAmounts;
  private final Money reservedMarginCapacity;
  private final Money availableMargin;
  private final Money riskBuffer;
  private final OptionalLong marginRatioPpm;
  private final StockRiskStatusV1 status;
  private final List<StockRiskPositionValuationV1> positions;
  private final boolean canOpenRisk;
  private final boolean requiresLiquidation;

  /**
   * 承载 Rust 已投影的风险快照字段。
   *
   * @param accountId 稳定的账户标识
   * @param policy 风险策略
   * @param asOfTick 评估 tick
   * @param cash 总现金
   * @param cashFree 可用现金
   * @param cashReservedOrder 订单预留现金
   * @param cashRestrictedShort 空头担保品
   * @param cashSettlementHoldback 结算扣留款
   * @param cashPayableReserve 应付准备金
   * @param loan 融资借款
   * @param debt 无担保债务
   * @param payable 已确认应付
   * @param longRiskValue 多头风险价值合计
   * @param shortRiskValue 空头风险价值合计
   * @param grossExposure 多头加空头价值
   * @param netExposure 多头减空头价值
   * @param marginEquity 风险权益
   * @param initialMargin 初始保证金合计
   * @param maintenanceMargin 维持保证金合计
   * @param reservedMarginCapacity 未结订单保证金预留
   * @param availableMargin 权益减保证金与现金预留
   * @param riskBuffer 权益减维持保证金
   * @param marginRatioPpm 可选的向下取整保证金比率
   * @param status 派生的风险状态
   * @param positions 逐持仓估值
   */
  public StockRiskSnapshotV1(
      String accountId,
      StockRiskPolicyV1 policy,
      long asOfTick,
      Money cash,
      Money cashFree,
      Money cashReservedOrder,
      Money cashRestrictedShort,
      Money cashSettlementHoldback,
      Money cashPayableReserve,
      Money loan,
      Money debt,
      Money payable,
      Money longRiskValue,
      Money shortRiskValue,
      Money grossExposure,
      Money netExposure,
      Money marginEquity,
      Money initialMargin,
      Money maintenanceMargin,
      Money warningMargin,
      Money liquidationMargin,
      boolean explicitMarginAmounts,
      Money reservedMarginCapacity,
      Money availableMargin,
      Money riskBuffer,
      OptionalLong marginRatioPpm,
      StockRiskStatusV1 status,
      List<StockRiskPositionValuationV1> positions,
      boolean canOpenRisk,
      boolean requiresLiquidation) {
    this.accountId = Objects.requireNonNull(accountId, "accountId");
    this.policy = Objects.requireNonNull(policy, "policy");
    this.asOfTick = asOfTick;
    this.cash = Objects.requireNonNull(cash, "cash");
    this.cashFree = Objects.requireNonNull(cashFree, "cashFree");
    this.cashReservedOrder = Objects.requireNonNull(cashReservedOrder, "cashReservedOrder");
    this.cashRestrictedShort = Objects.requireNonNull(cashRestrictedShort, "cashRestrictedShort");
    this.cashSettlementHoldback =
        Objects.requireNonNull(cashSettlementHoldback, "cashSettlementHoldback");
    this.cashPayableReserve = Objects.requireNonNull(cashPayableReserve, "cashPayableReserve");
    this.loan = Objects.requireNonNull(loan, "loan");
    this.debt = Objects.requireNonNull(debt, "debt");
    this.payable = Objects.requireNonNull(payable, "payable");
    this.longRiskValue = Objects.requireNonNull(longRiskValue, "longRiskValue");
    this.shortRiskValue = Objects.requireNonNull(shortRiskValue, "shortRiskValue");
    this.grossExposure = Objects.requireNonNull(grossExposure, "grossExposure");
    this.netExposure = Objects.requireNonNull(netExposure, "netExposure");
    this.marginEquity = Objects.requireNonNull(marginEquity, "marginEquity");
    this.initialMargin = Objects.requireNonNull(initialMargin, "initialMargin");
    this.maintenanceMargin = Objects.requireNonNull(maintenanceMargin, "maintenanceMargin");
    this.warningMargin = Objects.requireNonNull(warningMargin, "warningMargin");
    this.liquidationMargin = Objects.requireNonNull(liquidationMargin, "liquidationMargin");
    this.explicitMarginAmounts = explicitMarginAmounts;
    this.reservedMarginCapacity =
        Objects.requireNonNull(reservedMarginCapacity, "reservedMarginCapacity");
    this.availableMargin = Objects.requireNonNull(availableMargin, "availableMargin");
    this.riskBuffer = Objects.requireNonNull(riskBuffer, "riskBuffer");
    this.marginRatioPpm = Objects.requireNonNull(marginRatioPpm, "marginRatioPpm");
    this.status = Objects.requireNonNull(status, "status");
    Objects.requireNonNull(positions, "positions");
    List<StockRiskPositionValuationV1> copied =
        new ArrayList<StockRiskPositionValuationV1>(positions.size());
    for (StockRiskPositionValuationV1 position : positions) {
      copied.add(Objects.requireNonNull(position, "position"));
    }
    this.positions = Collections.unmodifiableList(copied);
    this.canOpenRisk = canOpenRisk;
    this.requiresLiquidation = requiresLiquidation;
  }

  /**
   * 返回账户标识。
   *
   * @return 稳定的账户 id
   */
  public String accountId() {
    return accountId;
  }

  /**
   * 返回风险策略。
   *
   * @return 带版本的风险策略
   */
  public StockRiskPolicyV1 policy() {
    return policy;
  }

  /**
   * 返回评估 tick。
   *
   * @return 非负评估 tick
   */
  public long asOfTick() {
    return asOfTick;
  }

  /**
   * 返回总现金。
   *
   * @return 非负总现金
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
   * @return 非负订单预留现金
   */
  public Money cashReservedOrder() {
    return cashReservedOrder;
  }

  /**
   * 返回空头担保品。
   *
   * @return 非负空头担保品
   */
  public Money cashRestrictedShort() {
    return cashRestrictedShort;
  }

  /**
   * 返回结算扣留款。
   *
   * @return 非负结算扣留款
   */
  public Money cashSettlementHoldback() {
    return cashSettlementHoldback;
  }

  /**
   * 返回应付准备金。
   *
   * @return 非负应付准备金
   */
  public Money cashPayableReserve() {
    return cashPayableReserve;
  }

  /**
   * 返回融资借款。
   *
   * @return 非负融资借款
   */
  public Money loan() {
    return loan;
  }

  /**
   * 返回无担保债务。
   *
   * @return 非负债务
   */
  public Money debt() {
    return debt;
  }

  /**
   * 返回已确认应付。
   *
   * @return 非负应付
   */
  public Money payable() {
    return payable;
  }

  /**
   * 返回多头风险价值。
   *
   * @return 非负多头价值
   */
  public Money longRiskValue() {
    return longRiskValue;
  }

  /**
   * 返回空头风险价值。
   *
   * @return 非负空头价值
   */
  public Money shortRiskValue() {
    return shortRiskValue;
  }

  /**
   * 返回总敞口。
   *
   * @return 非负总敞口
   */
  public Money grossExposure() {
    return grossExposure;
  }

  /**
   * 返回净敞口。
   *
   * @return 带符号净敞口
   */
  public Money netExposure() {
    return netExposure;
  }

  /**
   * 返回保证金权益。
   *
   * @return 带符号保证金权益
   */
  public Money marginEquity() {
    return marginEquity;
  }

  /**
   * 返回初始保证金。
   *
   * @return 非负初始保证金
   */
  public Money initialMargin() {
    return initialMargin;
  }

  /**
   * 返回维持保证金。
   *
   * @return 非负维持保证金
   */
  public Money maintenanceMargin() {
    return maintenanceMargin;
  }

  /**
   * 返回预警保证金合计。
   *
   * @return 非负金额
   */
  public Money warningMargin() {
    return warningMargin;
  }

  /**
   * 返回强平保证金合计。
   *
   * @return 非负金额
   */
  public Money liquidationMargin() {
    return liquidationMargin;
  }

  /**
   * 返回是否按逐持仓显式保证金金额判定风险状态。
   *
   * @return 显式保证金口径时为 {@code true}
   */
  public boolean explicitMarginAmounts() {
    return explicitMarginAmounts;
  }

  /**
   * 返回已预留的保证金容量。
   *
   * @return 非负未结订单保证金预留
   */
  public Money reservedMarginCapacity() {
    return reservedMarginCapacity;
  }

  /**
   * 返回可用保证金。
   *
   * @return 带符号可用保证金
   */
  public Money availableMargin() {
    return availableMargin;
  }

  /**
   * 返回风险缓冲。
   *
   * @return 带符号的权益减维持保证金
   */
  public Money riskBuffer() {
    return riskBuffer;
  }

  /**
   * 返回可选的向下取整保证金比率。
   *
   * @return 以 ppm 表示的比率，无敞口时为空
   */
  public OptionalLong marginRatioPpm() {
    return marginRatioPpm;
  }

  /**
   * 返回派生的风险状态。
   *
   * @return 风险状态
   */
  public StockRiskStatusV1 status() {
    return status;
  }

  /**
   * 返回是否允许开立新风险。
   *
   * @return 当状态和可用保证金允许新风险时为 {@code true}
   */
  public boolean canOpenRisk() {
    return canOpenRisk;
  }

  /**
   * 返回是否需要强制清算。
   *
   * @return 清算状态时为 {@code true}
   */
  public boolean requiresLiquidation() {
    return requiresLiquidation;
  }

  /**
   * 返回有序的持仓估值。
   *
   * @return 不可变有序估值
   */
  public List<StockRiskPositionValuationV1> positions() {
    return Collections.unmodifiableList(new ArrayList<StockRiskPositionValuationV1>(positions));
  }
}
