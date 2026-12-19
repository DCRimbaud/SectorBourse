// 股票风险输入：组合账户现金、负债、持仓和已提交标价。
// 输入必须绑定同一市场时点与代际；缺失、过期或未来标价不得按零风险处理。
package org.sectorbourse.contracts.risk;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.ledger.Money;

/**
 * 供单次股票风险评估使用的不可变账户证据。
 *
 * <p>该输入区分自由现金、订单预留、卖空抵押品、结算 扣留、应付准备金、债务以及带符号的持仓。它不包含游戏、UI、账本或 订单对象，并且每个标的保留一行持仓，因此聚合无法隐藏 重复的估值。
 */
public final class StockRiskInputV1 {
  private static final Comparator<StockRiskPositionV1> POSITION_ORDER =
      new Comparator<StockRiskPositionV1>() {
        @Override
        public int compare(StockRiskPositionV1 left, StockRiskPositionV1 right) {
          return left.instrumentId().compareTo(right.instrumentId());
        }
      };

  private final String accountId;
  private final StockRiskPolicyV1 policy;
  private final long asOfTick;
  private final Money cashFree;
  private final Money cashReservedOrder;
  private final Money cashRestrictedShort;
  private final Money cashSettlementHoldback;
  private final Money cashPayableReserve;
  private final Money loan;
  private final Money debt;
  private final Money payable;
  private final Money reservedMarginCapacity;
  private final List<StockRiskPositionV1> positions;

  /**
   * 创建一份完整的风险输入。
   *
   * @param accountId 稳定的可见 ASCII 账户标识
   * @param policy 带版本的风险策略
   * @param asOfTick 非负的评估 tick
   * @param cashFree 非负的自由现金
   * @param cashReservedOrder 非负的订单预留现金
   * @param cashRestrictedShort 非负的卖空抵押品
   * @param cashSettlementHoldback 非负的结算扣留
   * @param cashPayableReserve 非负的应付准备金
   * @param loan 非负的保证金贷款
   * @param debt 非负的无担保债务
   * @param payable 非负的已确认应付
   * @param reservedMarginCapacity 非负的未结订单保证金预留
   * @param positions 带符号的持仓
   * @throws IllegalArgumentException 如果金额为负、持仓重复或 tick 为 负数
   */
  public StockRiskInputV1(
      String accountId,
      StockRiskPolicyV1 policy,
      long asOfTick,
      Money cashFree,
      Money cashReservedOrder,
      Money cashRestrictedShort,
      Money cashSettlementHoldback,
      Money cashPayableReserve,
      Money loan,
      Money debt,
      Money payable,
      Money reservedMarginCapacity,
      List<StockRiskPositionV1> positions) {
    this.accountId = StockRiskContractText.requireIdentifier(accountId, "accountId", 64);
    this.policy = Objects.requireNonNull(policy, "policy");
    if (asOfTick < 0L) {
      throw new IllegalArgumentException("asOfTick must be non-negative");
    }
    this.asOfTick = asOfTick;
    this.cashFree = nonNegative(cashFree, "cashFree");
    this.cashReservedOrder = nonNegative(cashReservedOrder, "cashReservedOrder");
    this.cashRestrictedShort = nonNegative(cashRestrictedShort, "cashRestrictedShort");
    this.cashSettlementHoldback = nonNegative(cashSettlementHoldback, "cashSettlementHoldback");
    this.cashPayableReserve = nonNegative(cashPayableReserve, "cashPayableReserve");
    this.loan = nonNegative(loan, "loan");
    this.debt = nonNegative(debt, "debt");
    this.payable = nonNegative(payable, "payable");
    this.reservedMarginCapacity = nonNegative(reservedMarginCapacity, "reservedMarginCapacity");
    Objects.requireNonNull(positions, "positions");
    // 排序前先复制，以便调用方在验证后无法修改该风险输入。
    List<StockRiskPositionV1> copied = new ArrayList<StockRiskPositionV1>(positions.size());
    for (StockRiskPositionV1 position : positions) {
      copied.add(Objects.requireNonNull(position, "position"));
    }
    Collections.sort(copied, POSITION_ORDER);
    // 计算器为每个持仓输出一个估值。重复的标的会使
    // 聚合结果产生歧义，并可能隐藏两个不同的估值时间戳。
    for (int index = 1; index < copied.size(); index++) {
      if (copied.get(index - 1).instrumentId().equals(copied.get(index).instrumentId())) {
        throw new IllegalArgumentException("risk positions must have unique instruments");
      }
    }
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
   * @return 带版本的策略
   */
  public StockRiskPolicyV1 policy() {
    return policy;
  }

  /**
   * 返回评估 tick。
   *
   * @return 非负的 tick
   */
  public long asOfTick() {
    return asOfTick;
  }

  /**
   * 返回自由现金。
   *
   * @return 非负的自由现金
   */
  public Money cashFree() {
    return cashFree;
  }

  /**
   * 返回订单预留现金。
   *
   * @return 非负的预留现金
   */
  public Money cashReservedOrder() {
    return cashReservedOrder;
  }

  /**
   * 返回卖空抵押品。
   *
   * @return 非负的受限现金
   */
  public Money cashRestrictedShort() {
    return cashRestrictedShort;
  }

  /**
   * 返回结算扣留。
   *
   * @return 非负的扣留
   */
  public Money cashSettlementHoldback() {
    return cashSettlementHoldback;
  }

  /**
   * 返回应付准备金。
   *
   * @return 非负的准备金
   */
  public Money cashPayableReserve() {
    return cashPayableReserve;
  }

  /**
   * 返回保证金贷款。
   *
   * @return 非负的贷款
   */
  public Money loan() {
    return loan;
  }

  /**
   * 返回无担保债务。
   *
   * @return 非负的债务
   */
  public Money debt() {
    return debt;
  }

  /**
   * 返回已确认应付。
   *
   * @return 非负的应付
   */
  public Money payable() {
    return payable;
  }

  /**
   * 返回未结订单保证金预留。
   *
   * @return 非负的预留
   */
  public Money reservedMarginCapacity() {
    return reservedMarginCapacity;
  }

  /**
   * 返回按标的标识排序的持仓。
   *
   * @return 不可变的有序持仓
   */
  public List<StockRiskPositionV1> positions() {
    return Collections.unmodifiableList(new ArrayList<StockRiskPositionV1>(positions));
  }

  private static Money nonNegative(Money value, String label) {
    Objects.requireNonNull(value, label);
    if (value.isNegative()) {
      throw new IllegalArgumentException(label + " must be non-negative");
    }
    return value;
  }
}
