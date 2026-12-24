/*
 * 职责：把订单方向、整手、数量、最大可买上限与现金预占映射为 ABI143 typed DTO。
 * 边界：只复制字段和校验协议/DTO；不在 Java 执行数量、冲击、费用或最大可买计算。
 * 失败语义：Rust 拒绝转为 IllegalArgumentException；畸形响应或字段不一致 fail closed。
 */
package org.sectorbourse.adapters.starsector.trading;

import java.util.Objects;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.runtime.TerminalTradingSettingsV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp143ProjectOrderTicketQuantityRequestV1T;
import sxb.protocol.SxbOp143ProjectOrderTicketQuantityResultV1T;
import sxb.protocol.SxbOrderTicketQuantityCashReservationOutputV1T;
import sxb.protocol.SxbOrderTicketQuantityCashReservationRequestV1T;

/** 订单票据数量规则与现金买入预占的 Starsector Rust 端口。 */
public final class OrderTicketQuantityProjectionV1 {
  @FunctionalInterface
  interface Delivery {
    ResponseEnvelopeV1T invoke(SxbOp143ProjectOrderTicketQuantityRequestV1T request);
  }

  /** 进程内默认 ABI143 原生入口。 */
  public static final OrderTicketQuantityProjectionV1 INSTANCE =
      new OrderTicketQuantityProjectionV1(
          request ->
              LiveRuntimeTypedInvocationV1.invoke(
                  LiveOperation.PROJECT_ORDER_TICKET_QUANTITY,
                  request,
                  LiveRuntimeOperationContextV1.Origin.OBSERVER,
                  "order-ticket-quantity"));

  private final Delivery delivery;

  OrderTicketQuantityProjectionV1(Delivery delivery) {
    this.delivery = Objects.requireNonNull(delivery, "delivery");
  }

  public ProjectionV1 project(
      OrderSide side,
      long lotSizeUnits,
      long quantityUnits,
      Long rawMaximumUnits,
      CashReservationInputV1 cashReservation) {
    SxbOp143ProjectOrderTicketQuantityRequestV1T request =
        encodeRequest(side, lotSizeUnits, quantityUnits, rawMaximumUnits, cashReservation);
    final ResponseEnvelopeV1T response;
    try {
      response = Objects.requireNonNull(delivery.invoke(request), "order ticket quantity response");
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("order ticket quantity native call failed", failure);
    }
    return parseResponse(response);
  }

  static SxbOp143ProjectOrderTicketQuantityRequestV1T encodeRequest(
      OrderSide side,
      long lotSizeUnits,
      long quantityUnits,
      Long rawMaximumUnits,
      CashReservationInputV1 cashReservation) {
    Objects.requireNonNull(side, "side");
    SxbOp143ProjectOrderTicketQuantityRequestV1T request =
        new SxbOp143ProjectOrderTicketQuantityRequestV1T();
    request.setSchemaVersion(1L);
    request.setSide(side == OrderSide.BUY ? "BUY" : "SELL");
    request.setLotSizeUnits(lotSizeUnits);
    request.setQuantityUnits(quantityUnits);
    request.setHasRawMaximumUnits(rawMaximumUnits != null);
    if (rawMaximumUnits != null) {
      request.setRawMaximumUnits(rawMaximumUnits.longValue());
    }
    if (cashReservation != null) {
      SxbOrderTicketQuantityCashReservationRequestV1T financing =
          new SxbOrderTicketQuantityCashReservationRequestV1T();
      financing.setPolicyId(cashReservation.policyId);
      financing.setBasePriceRaw(cashReservation.basePriceRaw);
      financing.setBaseVolumeAtOpenUnits(cashReservation.baseVolumeAtOpenUnits);
      financing.setInventoryPressureBpsMinorUnits(cashReservation.inventoryPressureBpsMinorUnits);
      financing.setImpactAmplitudeBpsMinorUnits(cashReservation.impactAmplitudeBpsMinorUnits);
      financing.setImpactBufferBpsMinorUnits(cashReservation.impactBufferBpsMinorUnits);
      financing.setPriceBufferBpsMinorUnits(cashReservation.priceBufferBpsMinorUnits);
      financing.setFeeRateBpsMinorUnits(cashReservation.feeRateBpsMinorUnits);
      financing.setMinimumFeeMinorUnits(cashReservation.minimumFeeMinorUnits);
      financing.setHasSpendableCashMinorUnits(cashReservation.spendableCashMinorUnits != null);
      if (cashReservation.spendableCashMinorUnits != null) {
        financing.setSpendableCashMinorUnits(cashReservation.spendableCashMinorUnits.longValue());
      }
      request.setCashReservation(financing);
    }
    return request;
  }

  static ProjectionV1 parseResponse(ResponseEnvelopeV1T response) {
    Objects.requireNonNull(response, "order ticket quantity response");
    if (response.getStatus() == LiveStatus.INVALID_INPUT) {
      String diagnostic = response.getDiagnosticCode();
      if (diagnostic == null || diagnostic.isEmpty()) {
        diagnostic = response.getDiagnostic();
      }
      if (diagnostic == null || diagnostic.isEmpty()) {
        throw new IllegalStateException("order ticket quantity failure payload is inconsistent");
      }
      throw new IllegalArgumentException(diagnostic);
    }
    if (response.getStatus() != LiveStatus.PROJECTED || response.getDiagnosticCode() != null) {
      throw new IllegalStateException("order ticket quantity response status is inconsistent");
    }
    SxbOp143ProjectOrderTicketQuantityResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp143(response);
    if (!result.getHasMinimumQuantityUnits()
        || !result.getHasQuantityStepUnits()
        || !result.getHasRequestedQuantityValid()
        || !result.getHasNormalizedQuantityUnits()) {
      throw new IllegalStateException("order ticket quantity required fields are missing");
    }
    long minimum = positiveProjectedLong(result.getMinimumQuantityUnits(), "minimumQuantityUnits");
    long step = positiveProjectedLong(result.getQuantityStepUnits(), "quantityStepUnits");
    long normalized =
        positiveProjectedLong(result.getNormalizedQuantityUnits(), "normalizedQuantityUnits");
    Long bounded =
        result.getHasBoundedMaximumBuyQuantityUnits()
            ? optionalProjectedLong(
                result.getBoundedMaximumBuyQuantityUnits(), "boundedMaximumBuyQuantityUnits")
            : null;
    EstimateV1 cashReservation = mapCashReservation(result.getCashReservation());
    Long maximumAffordable =
        result.getHasMaximumAffordableCashBuyQuantityUnits()
            ? optionalProjectedLong(
                result.getMaximumAffordableCashBuyQuantityUnits(),
                "maximumAffordableCashBuyQuantityUnits")
            : null;
    return new ProjectionV1(
        minimum,
        step,
        result.getRequestedQuantityValid(),
        normalized,
        bounded,
        cashReservation,
        maximumAffordable);
  }

  private static EstimateV1 mapCashReservation(
      SxbOrderTicketQuantityCashReservationOutputV1T source) {
    if (source == null) {
      return null;
    }
    long principal = nonNegative(source.getPrincipalMinorUnits(), "principalMinorUnits");
    long fee = nonNegative(source.getFeeMinorUnits(), "feeMinorUnits");
    long impact = nonNegative(source.getImpactMinorUnits(), "impactMinorUnits");
    long total = nonNegative(source.getTotalMinorUnits(), "totalMinorUnits");
    try {
      long expected = Math.addExact(Math.addExact(principal, fee), impact);
      if (expected != total) {
        throw new IllegalStateException("order ticket cash reservation total is inconsistent");
      }
    } catch (ArithmeticException failure) {
      throw new IllegalStateException("order ticket cash reservation total overflow", failure);
    }
    return new EstimateV1(principal, fee, impact, total);
  }

  private static long positiveProjectedLong(long value, String label) {
    if (value <= 0L || value > TerminalTradingSettingsV1.MAX_ORDER_QUANTITY) {
      throw new IllegalStateException("order ticket quantity field is outside range: " + label);
    }
    return value;
  }

  private static Long optionalProjectedLong(long value, String label) {
    if (value < 0L || value > TerminalTradingSettingsV1.MAX_ORDER_QUANTITY) {
      throw new IllegalStateException("order ticket quantity field is outside range: " + label);
    }
    return Long.valueOf(value);
  }

  private static long nonNegative(long value, String label) {
    if (value < 0L) {
      throw new IllegalStateException("order ticket cash reservation field is negative: " + label);
    }
    return value;
  }

  /** 现金买入预占的不可变输入字段。 */
  public static final class CashReservationInputV1 {
    private final String policyId;
    private final long basePriceRaw;
    private final long baseVolumeAtOpenUnits;
    private final long inventoryPressureBpsMinorUnits;
    private final long impactAmplitudeBpsMinorUnits;
    private final long impactBufferBpsMinorUnits;
    private final long priceBufferBpsMinorUnits;
    private final long feeRateBpsMinorUnits;
    private final long minimumFeeMinorUnits;
    private final Long spendableCashMinorUnits;

    public CashReservationInputV1(
        Price basePrice,
        long baseVolumeAtOpenUnits,
        RateBps inventoryPressureBps,
        OrderReservationPolicyV1 policy,
        RateBps impactAmplitudeBps,
        Long spendableCashMinorUnits) {
      Objects.requireNonNull(basePrice, "basePrice");
      Objects.requireNonNull(inventoryPressureBps, "inventoryPressureBps");
      Objects.requireNonNull(policy, "policy");
      Objects.requireNonNull(impactAmplitudeBps, "impactAmplitudeBps");
      this.policyId = policy.policyId();
      this.basePriceRaw = basePrice.raw();
      this.baseVolumeAtOpenUnits = baseVolumeAtOpenUnits;
      this.inventoryPressureBpsMinorUnits = inventoryPressureBps.minorUnits();
      this.impactAmplitudeBpsMinorUnits = impactAmplitudeBps.minorUnits();
      this.impactBufferBpsMinorUnits = policy.impactBufferBps().minorUnits();
      this.priceBufferBpsMinorUnits = policy.priceBufferBps().minorUnits();
      this.feeRateBpsMinorUnits = policy.feeRateBps().minorUnits();
      this.minimumFeeMinorUnits = policy.minimumFee().minorUnits();
      this.spendableCashMinorUnits = spendableCashMinorUnits;
    }
  }

  /** Rust 返回的数量规则、现金预占与最大可买投影。 */
  public static final class ProjectionV1 {
    private final long minimumQuantityUnits;
    private final long quantityStepUnits;
    private final boolean requestedQuantityValid;
    private final long normalizedQuantityUnits;
    private final Long boundedMaximumBuyQuantityUnits;
    private final EstimateV1 cashReservation;
    private final Long maximumAffordableCashBuyQuantityUnits;

    private ProjectionV1(
        long minimumQuantityUnits,
        long quantityStepUnits,
        boolean requestedQuantityValid,
        long normalizedQuantityUnits,
        Long boundedMaximumBuyQuantityUnits,
        EstimateV1 cashReservation,
        Long maximumAffordableCashBuyQuantityUnits) {
      this.minimumQuantityUnits = minimumQuantityUnits;
      this.quantityStepUnits = quantityStepUnits;
      this.requestedQuantityValid = requestedQuantityValid;
      this.normalizedQuantityUnits = normalizedQuantityUnits;
      this.boundedMaximumBuyQuantityUnits = boundedMaximumBuyQuantityUnits;
      this.cashReservation = cashReservation;
      this.maximumAffordableCashBuyQuantityUnits = maximumAffordableCashBuyQuantityUnits;
    }

    public long minimumQuantityUnits() {
      return minimumQuantityUnits;
    }

    public long quantityStepUnits() {
      return quantityStepUnits;
    }

    public boolean requestedQuantityValid() {
      return requestedQuantityValid;
    }

    public long normalizedQuantityUnits() {
      return normalizedQuantityUnits;
    }

    public Long boundedMaximumBuyQuantityUnits() {
      return boundedMaximumBuyQuantityUnits;
    }

    public EstimateV1 cashReservation() {
      return cashReservation;
    }

    public Long maximumAffordableCashBuyQuantityUnits() {
      return maximumAffordableCashBuyQuantityUnits;
    }
  }

  /** 单笔现金买入预占的 Rust 闭合结果。 */
  public static final class EstimateV1 {
    private final long principalMinorUnits;
    private final long feeMinorUnits;
    private final long impactMinorUnits;
    private final long totalMinorUnits;

    private EstimateV1(
        long principalMinorUnits, long feeMinorUnits, long impactMinorUnits, long totalMinorUnits) {
      this.principalMinorUnits = principalMinorUnits;
      this.feeMinorUnits = feeMinorUnits;
      this.impactMinorUnits = impactMinorUnits;
      this.totalMinorUnits = totalMinorUnits;
    }

    /** 由 ABI150 聚合结果构造只读预占摘要，不在 Java 重新计算费用或总额。 */
    public static EstimateV1 projected(
        long principalMinorUnits, long feeMinorUnits, long impactMinorUnits, long totalMinorUnits) {
      return new EstimateV1(principalMinorUnits, feeMinorUnits, impactMinorUnits, totalMinorUnits);
    }

    public long principalMinorUnits() {
      return principalMinorUnits;
    }

    public long feeMinorUnits() {
      return feeMinorUnits;
    }

    public long impactMinorUnits() {
      return impactMinorUnits;
    }

    public long totalMinorUnits() {
      return totalMinorUnits;
    }
  }
}
