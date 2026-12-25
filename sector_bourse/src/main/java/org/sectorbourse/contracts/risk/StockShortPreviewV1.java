/*
 * 职责：承载 ABI13 股票空头开仓预览的只读 DTO。
 * 边界：Java 只保存 Rust 已投影的报价、借券、担保、费用和风险证据，不重复校验。
 */
package org.sectorbourse.contracts.risk;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.contracts.execution.OrderType;

/** 股票空头开仓的只读经济预览。 */
public final class StockShortPreviewV1 {
  private final String orderId;
  private final String accountId;
  private final String instrumentId;
  private final String generationId;
  private final long dayId;
  private final long tick;
  private final OrderType orderType;
  private final long requestedQuantityUnits;
  private final Long limitPriceRaw;
  private final long referencePriceRaw;
  private final long expectedFillPriceRaw;
  private final boolean limitSatisfied;
  private final long grossProceedsMinorUnits;
  private final long estimatedOrderFeeMinorUnits;
  private final String borrowPoolId;
  private final String borrowPoolStateHash;
  private final Long borrowDailyFeeRateBps;
  private final long estimatedDailyBorrowFeeMinorUnits;
  private final long availableBorrowUnits;
  private final long cashFreeMinorUnits;
  private final long estimatedInitialMarginMinorUnits;
  private final long estimatedMaintenanceMarginMinorUnits;
  private final String riskPolicyId;
  private final String riskPolicyHash;
  private final String riskStatus;
  private final String riskReasonCode;
  private final boolean canOpen;
  private final String reasonCode;

  /** 承载 Rust 已投影的空头预览字段。 */
  public StockShortPreviewV1(
      String orderId,
      String accountId,
      String instrumentId,
      String generationId,
      long dayId,
      long tick,
      OrderType orderType,
      long requestedQuantityUnits,
      Long limitPriceRaw,
      long referencePriceRaw,
      long expectedFillPriceRaw,
      boolean limitSatisfied,
      long grossProceedsMinorUnits,
      long estimatedOrderFeeMinorUnits,
      String borrowPoolId,
      String borrowPoolStateHash,
      Long borrowDailyFeeRateBps,
      long estimatedDailyBorrowFeeMinorUnits,
      long availableBorrowUnits,
      long cashFreeMinorUnits,
      long estimatedInitialMarginMinorUnits,
      long estimatedMaintenanceMarginMinorUnits,
      String riskPolicyId,
      String riskPolicyHash,
      String riskStatus,
      String riskReasonCode,
      boolean canOpen,
      String reasonCode) {
    this.orderId = Objects.requireNonNull(orderId, "orderId");
    this.accountId = Objects.requireNonNull(accountId, "accountId");
    this.instrumentId = Objects.requireNonNull(instrumentId, "instrumentId");
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    this.dayId = dayId;
    this.tick = tick;
    this.orderType = Objects.requireNonNull(orderType, "orderType");
    this.requestedQuantityUnits = requestedQuantityUnits;
    this.limitPriceRaw = limitPriceRaw;
    this.referencePriceRaw = referencePriceRaw;
    this.expectedFillPriceRaw = expectedFillPriceRaw;
    this.limitSatisfied = limitSatisfied;
    this.grossProceedsMinorUnits = grossProceedsMinorUnits;
    this.estimatedOrderFeeMinorUnits = estimatedOrderFeeMinorUnits;
    this.borrowPoolId = borrowPoolId;
    this.borrowPoolStateHash = borrowPoolStateHash;
    this.borrowDailyFeeRateBps = borrowDailyFeeRateBps;
    this.estimatedDailyBorrowFeeMinorUnits = estimatedDailyBorrowFeeMinorUnits;
    this.availableBorrowUnits = availableBorrowUnits;
    this.cashFreeMinorUnits = cashFreeMinorUnits;
    this.estimatedInitialMarginMinorUnits = estimatedInitialMarginMinorUnits;
    this.estimatedMaintenanceMarginMinorUnits = estimatedMaintenanceMarginMinorUnits;
    this.riskPolicyId = Objects.requireNonNull(riskPolicyId, "riskPolicyId");
    this.riskPolicyHash = Objects.requireNonNull(riskPolicyHash, "riskPolicyHash");
    this.riskStatus = riskStatus;
    this.riskReasonCode = riskReasonCode;
    this.canOpen = canOpen;
    this.reasonCode = reasonCode;
  }

  /** 返回确定性订单身份。 */
  public String orderId() {
    return orderId;
  }

  /** 返回账户身份。 */
  public String accountId() {
    return accountId;
  }

  /** 返回标的身份。 */
  public String instrumentId() {
    return instrumentId;
  }

  /** 返回保存代。 */
  public String generationId() {
    return generationId;
  }

  /** 返回游戏日。 */
  public long dayId() {
    return dayId;
  }

  /** 返回全局 tick。 */
  public long tick() {
    return tick;
  }

  /** 返回订单类型。 */
  public OrderType orderType() {
    return orderType;
  }

  /** 返回请求数量。 */
  public long requestedQuantityUnits() {
    return requestedQuantityUnits;
  }

  /** 返回可选限价原始值。 */
  public OptionalLong limitPriceRaw() {
    return optionalLong(limitPriceRaw);
  }

  /** 返回参考价原始值。 */
  public long referencePriceRaw() {
    return referencePriceRaw;
  }

  /** 返回预期成交价原始值。 */
  public long expectedFillPriceRaw() {
    return expectedFillPriceRaw;
  }

  /** 返回当前报价是否穿越限价。 */
  public boolean limitSatisfied() {
    return limitSatisfied;
  }

  /** 返回卖出毛收入。 */
  public long grossProceedsMinorUnits() {
    return grossProceedsMinorUnits;
  }

  /** 返回订单费用估算。 */
  public long estimatedOrderFeeMinorUnits() {
    return estimatedOrderFeeMinorUnits;
  }

  /** 返回可选借券池身份。 */
  public Optional<String> borrowPoolId() {
    return Optional.ofNullable(borrowPoolId);
  }

  /** 返回可选借券池状态哈希。 */
  public Optional<String> borrowPoolStateHash() {
    return Optional.ofNullable(borrowPoolStateHash);
  }

  /** 返回可选借券日费率。 */
  public OptionalLong borrowDailyFeeRateBps() {
    return optionalLong(borrowDailyFeeRateBps);
  }

  /** 返回单日借券费估算。 */
  public long estimatedDailyBorrowFeeMinorUnits() {
    return estimatedDailyBorrowFeeMinorUnits;
  }

  /** 返回可借数量。 */
  public long availableBorrowUnits() {
    return availableBorrowUnits;
  }

  /** 返回自由现金。 */
  public long cashFreeMinorUnits() {
    return cashFreeMinorUnits;
  }

  /** 返回估算初始保证金。 */
  public long estimatedInitialMarginMinorUnits() {
    return estimatedInitialMarginMinorUnits;
  }

  /** 返回估算维持保证金。 */
  public long estimatedMaintenanceMarginMinorUnits() {
    return estimatedMaintenanceMarginMinorUnits;
  }

  /** 返回风险策略身份。 */
  public String riskPolicyId() {
    return riskPolicyId;
  }

  /** 返回风险策略哈希。 */
  public String riskPolicyHash() {
    return riskPolicyHash;
  }

  /** 返回可选风险状态。 */
  public Optional<String> riskStatus() {
    return Optional.ofNullable(riskStatus);
  }

  /** 返回可选风险不可用原因。 */
  public Optional<String> riskReasonCode() {
    return Optional.ofNullable(riskReasonCode);
  }

  /** 判断当前经济条件是否允许空头意图。 */
  public boolean canOpen() {
    return canOpen;
  }

  /** 返回可选阻断原因。 */
  public Optional<String> reasonCode() {
    return Optional.ofNullable(reasonCode);
  }

  private static OptionalLong optionalLong(Long value) {
    return value == null ? OptionalLong.empty() : OptionalLong.of(value.longValue());
  }
}
