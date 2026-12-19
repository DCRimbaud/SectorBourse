// 不可变类 ReservationV1 表示保守的 MVP 订单预占，含现金本金、手续费、冲击缓冲和逐单杠杆。
// 不变量：预占数量与版本严格为正，现金卖出不得预占任何现金缓冲。
// 失败条件：标识非可见 ASCII、金额为负或买入缺少正现金本金时构造抛出异常。
// 最近修改：2026-12-11

package org.sectorbourse.contracts.order;

import java.util.Objects;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.persistence.GenerationId;

/**
 * 不可变的保守订单预占。
 *
 * <p>现金买入预占可用现金加手续费与冲击缓冲。现金卖出预占已持有的多头 数量。任何预占都不得代表借款、保证金或空头敞口。
 */
public final class ReservationV1 {
  /** 稳定的预占标识。 */
  private final String reservationId;

  /** 所属账户标识。 */
  private final String accountId;

  /** 持久化保存代数栅栏。 */
  private final GenerationId generationId;

  /** 所属订单标识。 */
  private final String orderId;

  /** 标的标识。 */
  private final String instrumentId;

  /** 预占用途。 */
  private final ReservationKind kind;

  /** 严格为正的预占数量。 */
  private final Quantity reservedQuantity;

  /** 保守的预占参考价格。 */
  private final Price referencePrice;

  /** 预占的现金本金。 */
  private final Money marginAmount;

  /** 预占的手续费缓冲。 */
  private final Money feeBuffer;

  /** 预占的冲击缓冲。 */
  private final Money impactBuffer;

  /** 额外的现金缓冲；本 MVP 中为零。 */
  private final Money cashBuffer;

  /** 逐单保证金杠杆；现金和卖出路径固定为 1.0x。 */
  private final MarginLeverageV1 marginLeverage;

  /** 预占策略标识。 */
  private final String riskPolicyId;

  /** 预占策略哈希。 */
  private final String riskPolicyHash;

  /** 严格为正且单调递增的预占版本。 */
  private final long reservationVersion;

  /** 预占创建的 tick。 */
  private final long createdMoment;

  /** 当前预占状态。 */
  private final ReservationState state;

  /**
   * 创建一个不可变的 MVP 预占。
   *
   * @param reservationId 稳定的可见 ASCII 预占标识
   * @param accountId 稳定的可见 ASCII 账户标识
   * @param generationId 持久化保存代数
   * @param orderId 稳定的可见 ASCII 订单标识
   * @param instrumentId 稳定的可见 ASCII 标的标识
   * @param kind 预占用途
   * @param reservedQuantity 严格为正的预占数量
   * @param referencePrice 保守的参考价格
   * @param marginAmount 非负的现金本金
   * @param feeBuffer 非负的手续费缓冲
   * @param impactBuffer 非负的冲击缓冲
   * @param cashBuffer 非负的额外现金缓冲
   * @param riskPolicyId 稳定的可见 ASCII 策略标识
   * @param riskPolicyHash 小写 SHA-256 策略哈希
   * @param reservationVersion 严格为正的预占版本
   * @param createdMoment 非负的创建 tick
   * @param state 预占状态
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果数量、金额、标识或版本无效
   */
  public ReservationV1(
      String reservationId,
      String accountId,
      GenerationId generationId,
      String orderId,
      String instrumentId,
      ReservationKind kind,
      Quantity reservedQuantity,
      Price referencePrice,
      Money marginAmount,
      Money feeBuffer,
      Money impactBuffer,
      Money cashBuffer,
      String riskPolicyId,
      String riskPolicyHash,
      long reservationVersion,
      long createdMoment,
      ReservationState state) {
    this(
        reservationId,
        accountId,
        generationId,
        orderId,
        instrumentId,
        kind,
        reservedQuantity,
        referencePrice,
        marginAmount,
        feeBuffer,
        impactBuffer,
        cashBuffer,
        defaultLeverageFor(kind),
        riskPolicyId,
        riskPolicyHash,
        reservationVersion,
        createdMoment,
        state);
  }

  /**
   * 创建带逐单保证金杠杆的预占。
   *
   * @param reservationId 稳定的可见 ASCII 预占标识
   * @param accountId 稳定的可见 ASCII 账户标识
   * @param generationId 持久化保存代数
   * @param orderId 稳定的可见 ASCII 订单标识
   * @param instrumentId 稳定的可见 ASCII 标的标识
   * @param kind 预占用途
   * @param reservedQuantity 严格为正的预占数量
   * @param referencePrice 保守的参考价格
   * @param marginAmount 非负的现金本金或保证金
   * @param feeBuffer 非负的手续费缓冲
   * @param impactBuffer 非负的冲击缓冲
   * @param cashBuffer 非负的额外现金缓冲
   * @param marginLeverage 逐单保证金杠杆
   * @param riskPolicyId 稳定的可见 ASCII 策略标识
   * @param riskPolicyHash 小写 SHA-256 策略哈希
   * @param reservationVersion 严格为正的预占版本
   * @param createdMoment 非负的创建 tick
   * @param state 预占状态
   */
  public ReservationV1(
      String reservationId,
      String accountId,
      GenerationId generationId,
      String orderId,
      String instrumentId,
      ReservationKind kind,
      Quantity reservedQuantity,
      Price referencePrice,
      Money marginAmount,
      Money feeBuffer,
      Money impactBuffer,
      Money cashBuffer,
      MarginLeverageV1 marginLeverage,
      String riskPolicyId,
      String riskPolicyHash,
      long reservationVersion,
      long createdMoment,
      ReservationState state) {
    this.reservationId = OrderContractText.requireIdentifier(reservationId, "reservationId", 128);
    this.accountId = OrderContractText.requireIdentifier(accountId, "accountId", 64);
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    this.orderId = OrderContractText.requireIdentifier(orderId, "orderId", 128);
    this.instrumentId = OrderContractText.requireIdentifier(instrumentId, "instrumentId", 128);
    this.kind = Objects.requireNonNull(kind, "kind");
    this.reservedQuantity = Objects.requireNonNull(reservedQuantity, "reservedQuantity");
    if (reservedQuantity.units() <= 0L) {
      throw new IllegalArgumentException("reservedQuantity must be strictly positive");
    }
    this.referencePrice = Objects.requireNonNull(referencePrice, "referencePrice");
    this.marginAmount = nonNegative(marginAmount, "marginAmount");
    this.feeBuffer = nonNegative(feeBuffer, "feeBuffer");
    this.impactBuffer = nonNegative(impactBuffer, "impactBuffer");
    this.cashBuffer = nonNegative(cashBuffer, "cashBuffer");
    this.marginLeverage = Objects.requireNonNull(marginLeverage, "marginLeverage");
    if (kind != ReservationKind.OPEN_MARGIN_LONG
        && !marginLeverage.equals(defaultLeverageFor(kind))) {
      throw new IllegalArgumentException("reservation kind does not support custom leverage");
    }
    this.riskPolicyId = OrderContractText.requireIdentifier(riskPolicyId, "riskPolicyId", 128);
    this.riskPolicyHash = OrderContractText.requireSha256(riskPolicyHash, "riskPolicyHash");
    if (reservationVersion <= 0L) {
      throw new IllegalArgumentException("reservationVersion must be strictly positive");
    }
    if (createdMoment < 0L) {
      throw new IllegalArgumentException("createdMoment must be non-negative");
    }
    this.reservationVersion = reservationVersion;
    this.createdMoment = createdMoment;
    this.state = Objects.requireNonNull(state, "state");
    if (kind == ReservationKind.CLOSE_LONG
        && (marginAmount.isPositive()
            || feeBuffer.isPositive()
            || impactBuffer.isPositive()
            || cashBuffer.isPositive())) {
      throw new IllegalArgumentException("cash sell reservation must not reserve cash buffers");
    }
    if ((kind == ReservationKind.OPEN_CASH_BUY
            || kind == ReservationKind.OPEN_MARGIN_LONG
            || kind == ReservationKind.OPEN_SHORT
            || kind == ReservationKind.CLOSE_SHORT)
        && !marginAmount.isPositive()) {
      throw new IllegalArgumentException("open reservation requires positive principal or margin");
    }
  }

  /**
   * 返回稳定的预占标识。
   *
   * @return 可见 ASCII 标识
   */
  public String reservationId() {
    return reservationId;
  }

  /**
   * 返回所属账户标识。
   *
   * @return 可见 ASCII 账户标识
   */
  public String accountId() {
    return accountId;
  }

  /**
   * 返回持久化保存代数。
   *
   * @return 十位数字的代数
   */
  public GenerationId generationId() {
    return generationId;
  }

  /**
   * 返回所属订单标识。
   *
   * @return 可见 ASCII 订单标识
   */
  public String orderId() {
    return orderId;
  }

  /**
   * 返回标的标识。
   *
   * @return 可见 ASCII 标的标识
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回预占用途。
   *
   * @return 预占类型
   */
  public ReservationKind kind() {
    return kind;
  }

  /**
   * 返回预占数量。
   *
   * @return 严格为正的数量
   */
  public Quantity reservedQuantity() {
    return reservedQuantity;
  }

  /**
   * 返回保守的参考价格。
   *
   * @return 正的价格
   */
  public Price referencePrice() {
    return referencePrice;
  }

  /**
   * 返回预占的现金本金。
   *
   * @return 非负金额
   */
  public Money marginAmount() {
    return marginAmount;
  }

  /** 返回占用影子保证金 journal 的金额；现金买入和卖出预占为零。 */
  public Money marginCapacityAmount() {
    return kind == ReservationKind.OPEN_MARGIN_LONG || kind == ReservationKind.OPEN_SHORT
        ? marginAmount
        : Money.zero();
  }

  /**
   * 返回手续费缓冲。
   *
   * @return 非负金额
   */
  public Money feeBuffer() {
    return feeBuffer;
  }

  /**
   * 返回冲击缓冲。
   *
   * @return 非负金额
   */
  public Money impactBuffer() {
    return impactBuffer;
  }

  /**
   * 返回额外的现金缓冲。
   *
   * @return 非负金额
   */
  public Money cashBuffer() {
    return cashBuffer;
  }

  /**
   * 返回逐单保证金杠杆。
   *
   * @return 已校验杠杆
   */
  public MarginLeverageV1 marginLeverage() {
    return marginLeverage;
  }

  /**
   * 返回买入的总预占现金，卖出则返回零。
   *
   * @return 非负的总现金预占
   */
  public Money totalCashReservation() {
    Money principal =
        kind == ReservationKind.OPEN_CASH_BUY || kind == ReservationKind.CLOSE_SHORT
            ? marginAmount
            : Money.zero();
    return principal.plus(feeBuffer).plus(impactBuffer).plus(cashBuffer);
  }

  /**
   * 返回风控策略标识。
   *
   * @return 可见 ASCII 策略标识
   */
  public String riskPolicyId() {
    return riskPolicyId;
  }

  /**
   * 返回预占策略哈希。
   *
   * @return 小写 SHA-256 哈希
   */
  public String riskPolicyHash() {
    return riskPolicyHash;
  }

  /**
   * 返回预占版本。
   *
   * @return 严格为正的版本
   */
  public long reservationVersion() {
    return reservationVersion;
  }

  /**
   * 返回创建 tick。
   *
   * @return 非负 tick
   */
  public long createdMoment() {
    return createdMoment;
  }

  /**
   * 返回预占状态。
   *
   * @return 不可变状态
   */
  public ReservationState state() {
    return state;
  }

  /**
   * 返回处于另一生命周期状态的副本。
   *
   * @param nextState 下一个预占状态
   * @return 状态已更新的不可变预占
   */
  public ReservationV1 withState(ReservationState nextState) {
    requireTransition(state, nextState);
    return new ReservationV1(
        reservationId,
        accountId,
        generationId,
        orderId,
        instrumentId,
        kind,
        reservedQuantity,
        referencePrice,
        marginAmount,
        feeBuffer,
        impactBuffer,
        cashBuffer,
        marginLeverage,
        riskPolicyId,
        riskPolicyHash,
        reservationVersion + 1L,
        createdMoment,
        nextState);
  }

  /** 比较所有持久化的预占字段。 */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof ReservationV1)) {
      return false;
    }
    ReservationV1 that = (ReservationV1) other;
    return reservationVersion == that.reservationVersion
        && createdMoment == that.createdMoment
        && reservationId.equals(that.reservationId)
        && accountId.equals(that.accountId)
        && generationId.equals(that.generationId)
        && orderId.equals(that.orderId)
        && instrumentId.equals(that.instrumentId)
        && kind == that.kind
        && reservedQuantity.equals(that.reservedQuantity)
        && referencePrice.equals(that.referencePrice)
        && marginAmount.equals(that.marginAmount)
        && feeBuffer.equals(that.feeBuffer)
        && impactBuffer.equals(that.impactBuffer)
        && cashBuffer.equals(that.cashBuffer)
        && marginLeverage.equals(that.marginLeverage)
        && riskPolicyId.equals(that.riskPolicyId)
        && riskPolicyHash.equals(that.riskPolicyHash)
        && state == that.state;
  }

  /** 返回与 {@link #equals(Object)} 一致的哈希。 */
  @Override
  public int hashCode() {
    return Objects.hash(
        reservationId,
        accountId,
        generationId,
        orderId,
        instrumentId,
        kind,
        reservedQuantity,
        referencePrice,
        marginAmount,
        feeBuffer,
        impactBuffer,
        cashBuffer,
        marginLeverage,
        riskPolicyId,
        riskPolicyHash,
        reservationVersion,
        createdMoment,
        state);
  }

  private static MarginLeverageV1 defaultLeverageFor(ReservationKind kind) {
    return kind == ReservationKind.OPEN_MARGIN_LONG || kind == ReservationKind.OPEN_SHORT
        ? MarginLeverageV1.defaults()
        : MarginLeverageV1.cash();
  }

  /** 强制执行预占状态转换矩阵。 */
  private static void requireTransition(ReservationState fromState, ReservationState toState) {
    if (toState == null) {
      throw new NullPointerException("nextState");
    }
    final boolean allowed;
    switch (fromState) {
      case HELD:
        allowed =
            toState == ReservationState.CONSUMED
                || toState == ReservationState.RELEASED
                || toState == ReservationState.QUARANTINED;
        break;
      case QUARANTINED:
        allowed = toState == ReservationState.RELEASED;
        break;
      case CONSUMED:
      case RELEASED:
      default:
        allowed = false;
        break;
    }
    if (!allowed) {
      throw new IllegalArgumentException(
          "illegal reservation transition from " + fromState + " to " + toState);
    }
  }

  /** 要求一个非负金额。 */
  private static Money nonNegative(Money value, String label) {
    Objects.requireNonNull(value, label);
    if (value.isNegative()) {
      throw new IllegalArgumentException(label + " must be non-negative");
    }
    return value;
  }
}
