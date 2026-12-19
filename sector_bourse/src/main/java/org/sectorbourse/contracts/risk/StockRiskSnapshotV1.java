// 股票风险快照：聚合输入、策略、风险结果和标价证据。
// 估值、保证金和状态必须使用同一策略与时点；哈希覆盖完整闭包，任何缺失证据都显式不可用。
package org.sectorbourse.contracts.risk;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import org.sectorbourse.contracts.ledger.Money;

/**
 * 一次股票风险评估的封闭结果。
 *
 * <p>构造器会拒绝任何与其明细行无法闭合的合计集合。这 使快照可安全用于 UI、清算规划、持久化证据和确定性 重放，而不是允许调用方发布半计算的账户数值。
 */
public final class StockRiskSnapshotV1 {
  private static final Comparator<StockRiskPositionValuationV1> POSITION_ORDER =
      new Comparator<StockRiskPositionValuationV1>() {
        @Override
        public int compare(StockRiskPositionValuationV1 left, StockRiskPositionValuationV1 right) {
          return left.instrumentId().compareTo(right.instrumentId());
        }
      };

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

  /**
   * 创建一个封闭的风险快照。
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
   * @throws IllegalArgumentException 如果各字段无法精确闭合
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
      List<StockRiskPositionValuationV1> positions) {
    this.accountId = StockRiskContractText.requireIdentifier(accountId, "accountId", 64);
    this.policy = Objects.requireNonNull(policy, "policy");
    if (asOfTick < 0L) {
      throw new IllegalArgumentException("asOfTick must be non-negative");
    }
    this.asOfTick = asOfTick;
    this.cash = nonNegative(cash, "cash");
    this.cashFree = nonNegative(cashFree, "cashFree");
    this.cashReservedOrder = nonNegative(cashReservedOrder, "cashReservedOrder");
    this.cashRestrictedShort = nonNegative(cashRestrictedShort, "cashRestrictedShort");
    this.cashSettlementHoldback = nonNegative(cashSettlementHoldback, "cashSettlementHoldback");
    this.cashPayableReserve = nonNegative(cashPayableReserve, "cashPayableReserve");
    this.loan = nonNegative(loan, "loan");
    this.debt = nonNegative(debt, "debt");
    this.payable = nonNegative(payable, "payable");
    this.longRiskValue = nonNegative(longRiskValue, "longRiskValue");
    this.shortRiskValue = nonNegative(shortRiskValue, "shortRiskValue");
    this.grossExposure = nonNegative(grossExposure, "grossExposure");
    this.netExposure = Objects.requireNonNull(netExposure, "netExposure");
    this.marginEquity = Objects.requireNonNull(marginEquity, "marginEquity");
    this.initialMargin = nonNegative(initialMargin, "initialMargin");
    this.maintenanceMargin = nonNegative(maintenanceMargin, "maintenanceMargin");
    this.warningMargin = nonNegative(warningMargin, "warningMargin");
    this.liquidationMargin = nonNegative(liquidationMargin, "liquidationMargin");
    this.explicitMarginAmounts = explicitMarginAmounts;
    if (liquidationMargin.compareTo(maintenanceMargin) > 0
        || maintenanceMargin.compareTo(warningMargin) > 0) {
      throw new IllegalArgumentException("margin threshold ordering is invalid");
    }
    this.reservedMarginCapacity = nonNegative(reservedMarginCapacity, "reservedMarginCapacity");
    this.availableMargin = Objects.requireNonNull(availableMargin, "availableMargin");
    this.riskBuffer = Objects.requireNonNull(riskBuffer, "riskBuffer");
    this.marginRatioPpm = Objects.requireNonNull(marginRatioPpm, "marginRatioPpm");
    this.status = Objects.requireNonNull(status, "status");
    Objects.requireNonNull(positions, "positions");

    // 现金在五个账户桶中被恰好划分一次。保持该等式
    // 可执行，可防止某个展示桶被遗漏或被重复计数。
    Money expectedCash =
        this.cashFree
            .plus(this.cashReservedOrder)
            .plus(this.cashRestrictedShort)
            .plus(this.cashSettlementHoldback)
            .plus(this.cashPayableReserve);
    if (!this.cash.equals(expectedCash)) {
      throw new IllegalArgumentException("cash subaccounts do not close");
    }
    // 总敞口是两侧绝对值之和；净敞口保留带符号的方向。
    if (!this.grossExposure.equals(this.longRiskValue.plus(this.shortRiskValue))
        || !this.netExposure.equals(this.longRiskValue.minus(this.shortRiskValue))) {
      throw new IllegalArgumentException("gross or net exposure does not close");
    }
    // 多头价值是资产，空头价值和所有融资义务是负债。
    Money expectedEquity =
        this.cash
            .plus(this.longRiskValue)
            .minus(this.shortRiskValue)
            .minus(this.loan)
            .minus(this.debt)
            .minus(this.payable);
    if (!this.marginEquity.equals(expectedEquity)) {
      throw new IllegalArgumentException("margin equity does not close");
    }
    // 初始保证金和两个未结订单预留竞争同一权益缓冲。
    Money expectedAvailable =
        this.marginEquity
            .minus(this.initialMargin)
            .minus(this.reservedMarginCapacity)
            .minus(this.cashReservedOrder);
    if (!this.availableMargin.equals(expectedAvailable)) {
      throw new IllegalArgumentException("available margin does not close");
    }
    if (!this.riskBuffer.equals(this.marginEquity.minus(this.maintenanceMargin))) {
      throw new IllegalArgumentException("risk buffer does not close");
    }

    // 在校验前复制并排序，使快照拥有不可变、确定性的行顺序。
    List<StockRiskPositionValuationV1> copied =
        new ArrayList<StockRiskPositionValuationV1>(positions.size());
    Money longSum = Money.zero();
    Money shortSum = Money.zero();
    Money initialSum = Money.zero();
    Money maintenanceSum = Money.zero();
    Money warningSum = Money.zero();
    Money liquidationSum = Money.zero();
    for (StockRiskPositionValuationV1 position : positions) {
      copied.add(Objects.requireNonNull(position, "position"));
      if (position.isLong()) {
        longSum = longSum.plus(position.riskNotional());
      } else {
        shortSum = shortSum.plus(position.riskNotional());
      }
      initialSum = initialSum.plus(position.initialMargin());
      maintenanceSum = maintenanceSum.plus(position.maintenanceMargin());
      warningSum = warningSum.plus(position.warningMargin());
      liquidationSum = liquidationSum.plus(position.liquidationMargin());
    }
    Collections.sort(copied, POSITION_ORDER);
    // 每个标的一行，镜像输入契约并保持合计证据可审计。
    for (int index = 1; index < copied.size(); index++) {
      if (copied.get(index - 1).instrumentId().equals(copied.get(index).instrumentId())) {
        throw new IllegalArgumentException("risk positions must have unique instruments");
      }
    }
    if (!longSum.equals(this.longRiskValue)
        || !shortSum.equals(this.shortRiskValue)
        || !initialSum.equals(this.initialMargin)
        || !maintenanceSum.equals(this.maintenanceMargin)
        || !warningSum.equals(this.warningMargin)
        || !liquidationSum.equals(this.liquidationMargin)) {
      throw new IllegalArgumentException("position valuation totals do not close");
    }
    // 状态是派生数据。应从封闭合计重新计算，而不是接受
    // 调用方提供的可能与保证金比率不一致的标签。
    validateStatus();
    this.positions = Collections.unmodifiableList(copied);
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
    return (status == StockRiskStatusV1.NO_EXPOSURE || status == StockRiskStatusV1.HEALTHY)
        && !availableMargin.isNegative();
  }

  /**
   * 返回是否需要强制清算。
   *
   * @return 清算状态时为 {@code true}
   */
  public boolean requiresLiquidation() {
    return status == StockRiskStatusV1.LIQUIDATION_REQUIRED;
  }

  /**
   * 返回有序的持仓估值。
   *
   * @return 不可变有序估值
   */
  public List<StockRiskPositionValuationV1> positions() {
    return Collections.unmodifiableList(new ArrayList<StockRiskPositionValuationV1>(positions));
  }

  private void validateStatus() {
    boolean noExposure = grossExposure.isZero();
    if (noExposure) {
      if (status != StockRiskStatusV1.NO_EXPOSURE || marginRatioPpm.isPresent()) {
        throw new IllegalArgumentException("no-exposure status requires empty margin ratio");
      }
      return;
    }
    if (!marginRatioPpm.isPresent()) {
      throw new IllegalArgumentException("exposed snapshot requires margin ratio");
    }
    StockRiskStatusV1 expected;
    if (!marginEquity.isPositive()) {
      expected = StockRiskStatusV1.LIQUIDATION_REQUIRED;
    } else if (explicitMarginAmounts) {
      expected =
          marginEquity.compareTo(warningMargin) > 0
              ? StockRiskStatusV1.HEALTHY
              : marginEquity.compareTo(maintenanceMargin) > 0
                  ? StockRiskStatusV1.WARNING
                  : marginEquity.compareTo(liquidationMargin) > 0
                      ? StockRiskStatusV1.MARGIN_CALL
                      : StockRiskStatusV1.LIQUIDATION_REQUIRED;
    } else {
      expected =
          marginRatioPpm.getAsLong() > policy.warningMarginRate().ppm()
              ? StockRiskStatusV1.HEALTHY
              : marginRatioPpm.getAsLong() > policy.maintenanceMarginRate().ppm()
                  ? StockRiskStatusV1.WARNING
                  : marginRatioPpm.getAsLong() > policy.liquidationMarginRate().ppm()
                      ? StockRiskStatusV1.MARGIN_CALL
                      : StockRiskStatusV1.LIQUIDATION_REQUIRED;
    }
    if (status != expected) {
      throw new IllegalArgumentException("risk status does not match margin ratio");
    }
  }

  private static Money nonNegative(Money value, String label) {
    Objects.requireNonNull(value, label);
    if (value.isNegative()) {
      throw new IllegalArgumentException(label + " must be non-negative");
    }
    return value;
  }
}
