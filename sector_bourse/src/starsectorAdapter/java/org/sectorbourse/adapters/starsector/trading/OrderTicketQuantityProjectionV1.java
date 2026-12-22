/*
 * 职责：把订单方向、整手、数量、最大可买上限与现金预占参数转发给无状态 Rust ABI143，
 * 并严格解析数量规则、现金预占明细和最大可买整手数量。
 * 边界：只做字段映射、严格 JSON 校验与不可变 DTO 构造，不在 Java 执行数量规则、冲击、
 * 费用或最大可买数量计算。
 * 失败语义：Rust 拒绝转为 IllegalArgumentException；原生不可用、畸形响应或字段不一致
 * 一律以 IllegalStateException fail closed。
 */
package org.sectorbourse.adapters.starsector.trading;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.runtime.TerminalTradingSettingsV1;

/** 订单票据数量规则与现金买入预占的 Starsector Rust 端口。 */
public final class OrderTicketQuantityProjectionV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESULT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "schemaVersion",
                  "status",
                  "minimumQuantityUnits",
                  "quantityStepUnits",
                  "requestedQuantityValid",
                  "normalizedQuantityUnits",
                  "boundedMaximumBuyQuantityUnits",
                  "cashReservation",
                  "maximumAffordableCashBuyQuantityUnits",
                  "diagnosticCode")));
  private static final Set<String> CASH_RESERVATION_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "principalMinorUnits", "feeMinorUnits", "impactMinorUnits", "totalMinorUnits")));

  /** 进程内默认 ABI143 原生入口。 */
  public static final OrderTicketQuantityProjectionV1 INSTANCE =
      new OrderTicketQuantityProjectionV1(SectorBourseNativeBridge::projectOrderTicketQuantity);

  private final UnaryOperator<String> nativeCall;

  OrderTicketQuantityProjectionV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  /**
   * 投影一笔票据的数量规则和可选现金预占结果。
   *
   * @param side 买卖方向
   * @param lotSizeUnits 正数整手股数
   * @param quantityUnits 当前输入或配置数量
   * @param rawMaximumUnits 可选的后端或保证金原始最大可买数量
   * @param cashReservation 可选现金买入预占输入
   * @return Rust 已校验的数量规则与预占投影
   */
  public ProjectionV1 project(
      OrderSide side,
      long lotSizeUnits,
      long quantityUnits,
      Long rawMaximumUnits,
      CashReservationInputV1 cashReservation) {
    Objects.requireNonNull(side, "side");
    return parseResponse(
        nativeCall.apply(
            requestJson(side, lotSizeUnits, quantityUnits, rawMaximumUnits, cashReservation)));
  }

  static String requestJson(
      OrderSide side,
      long lotSizeUnits,
      long quantityUnits,
      Long rawMaximumUnits,
      CashReservationInputV1 cashReservation) {
    Objects.requireNonNull(side, "side");
    StringBuilder request =
        new StringBuilder(384)
            .append("{\"schemaVersion\":1,\"side\":\"")
            .append(side == OrderSide.BUY ? "BUY" : "SELL")
            .append("\",\"lotSizeUnits\":")
            .append(lotSizeUnits)
            .append(",\"quantityUnits\":")
            .append(quantityUnits)
            .append(",\"rawMaximumUnits\":")
            .append(rawMaximumUnits == null ? "null" : rawMaximumUnits.toString())
            .append(",\"cashReservation\":");
    if (cashReservation == null) {
      request.append("null");
    } else {
      appendCashReservation(request, cashReservation);
    }
    return request.append('}').toString();
  }

  private static void appendCashReservation(
      StringBuilder request, CashReservationInputV1 financing) {
    request
        .append("{\"policyId\":")
        .append(quoted(financing.policyId))
        .append(",\"basePriceRaw\":")
        .append(financing.basePriceRaw)
        .append(",\"baseVolumeAtOpenUnits\":")
        .append(financing.baseVolumeAtOpenUnits)
        .append(",\"inventoryPressureBpsMinorUnits\":")
        .append(financing.inventoryPressureBpsMinorUnits)
        .append(",\"impactAmplitudeBpsMinorUnits\":")
        .append(financing.impactAmplitudeBpsMinorUnits)
        .append(",\"impactBufferBpsMinorUnits\":")
        .append(financing.impactBufferBpsMinorUnits)
        .append(",\"priceBufferBpsMinorUnits\":")
        .append(financing.priceBufferBpsMinorUnits)
        .append(",\"feeRateBpsMinorUnits\":")
        .append(financing.feeRateBpsMinorUnits)
        .append(",\"minimumFeeMinorUnits\":")
        .append(financing.minimumFeeMinorUnits)
        .append(",\"spendableCashMinorUnits\":")
        .append(
            financing.spendableCashMinorUnits == null
                ? "null"
                : financing.spendableCashMinorUnits.toString())
        .append('}');
  }

  static ProjectionV1 parseResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("order ticket quantity response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException("order ticket quantity response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESULT_FIELDS)) {
      throw new IllegalStateException("order ticket quantity response fields are not canonical");
    }
    if (requireLong(root, "schemaVersion") != SCHEMA_VERSION) {
      throw new IllegalStateException("order ticket quantity response schema is unsupported");
    }
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String) || ((String) diagnostic).isEmpty()) {
        throw new IllegalStateException("order ticket quantity failure payload is inconsistent");
      }
      for (String field : RESULT_FIELDS) {
        if (!field.equals("schemaVersion")
            && !field.equals("status")
            && !field.equals("diagnosticCode")
            && root.get(field) != null) {
          throw new IllegalStateException("order ticket quantity failure payload exposes values");
        }
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (!"PROJECTED".equals(status) || diagnostic != null) {
      throw new IllegalStateException("order ticket quantity response status is inconsistent");
    }
    long minimumQuantityUnits = requirePositiveProjectedLong(root, "minimumQuantityUnits");
    long quantityStepUnits = requirePositiveProjectedLong(root, "quantityStepUnits");
    if (!(root.get("requestedQuantityValid") instanceof Boolean)) {
      throw new IllegalStateException("order ticket quantity validity flag is missing");
    }
    boolean requestedQuantityValid = ((Boolean) root.get("requestedQuantityValid")).booleanValue();
    long normalizedQuantityUnits = requirePositiveProjectedLong(root, "normalizedQuantityUnits");
    Long boundedMaximumBuyQuantityUnits =
        optionalProjectedLong(root, "boundedMaximumBuyQuantityUnits");
    EstimateV1 cashReservation = parseCashReservation(root.get("cashReservation"));
    Long maximumAffordableCashBuyQuantityUnits =
        optionalProjectedLong(root, "maximumAffordableCashBuyQuantityUnits");
    return new ProjectionV1(
        minimumQuantityUnits,
        quantityStepUnits,
        requestedQuantityValid,
        normalizedQuantityUnits,
        boundedMaximumBuyQuantityUnits,
        cashReservation,
        maximumAffordableCashBuyQuantityUnits);
  }

  private static EstimateV1 parseCashReservation(Object value) {
    if (value == null) {
      return null;
    }
    if (!(value instanceof Map<?, ?>)) {
      throw new IllegalStateException("order ticket cash reservation is not an object");
    }
    @SuppressWarnings("unchecked")
    Map<String, Object> cash = (Map<String, Object>) value;
    if (!cash.keySet().equals(CASH_RESERVATION_FIELDS)) {
      throw new IllegalStateException("order ticket cash reservation fields are not canonical");
    }
    long principal = requireNonNegativeLong(cash, "principalMinorUnits");
    long fee = requireNonNegativeLong(cash, "feeMinorUnits");
    long impact = requireNonNegativeLong(cash, "impactMinorUnits");
    long total = requireNonNegativeLong(cash, "totalMinorUnits");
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

  private static long requirePositiveProjectedLong(Map<String, Object> root, String field) {
    long value = requireLong(root, field);
    if (value <= 0L || value > TerminalTradingSettingsV1.MAX_ORDER_QUANTITY) {
      throw new IllegalStateException("order ticket quantity field is outside range: " + field);
    }
    return value;
  }

  private static Long optionalProjectedLong(Map<String, Object> root, String field) {
    Object value = root.get(field);
    if (value == null) {
      return null;
    }
    if (!(value instanceof Long)) {
      throw new IllegalStateException("order ticket quantity field is not an integer: " + field);
    }
    long result = ((Long) value).longValue();
    if (result < 0L || result > TerminalTradingSettingsV1.MAX_ORDER_QUANTITY) {
      throw new IllegalStateException("order ticket quantity field is outside range: " + field);
    }
    return Long.valueOf(result);
  }

  private static long requireLong(Map<String, Object> root, String field) {
    Object value = root.get(field);
    if (!(value instanceof Long)) {
      throw new IllegalStateException("order ticket quantity field is not an integer: " + field);
    }
    return ((Long) value).longValue();
  }

  private static long requireNonNegativeLong(Map<String, Object> root, String field) {
    long value = requireLong(root, field);
    if (value < 0L) {
      throw new IllegalStateException("order ticket cash reservation field is negative: " + field);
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

    /**
     * 从宿主领域值复制协议字段，不做任何预占或费用计算。
     *
     * @param basePrice 用于预占的买价
     * @param baseVolumeAtOpenUnits 开盘基础活动量
     * @param inventoryPressureBps 当前库存压力
     * @param policy 现金预占策略
     * @param impactAmplitudeBps 当前市场冲击振幅
     * @param spendableCashMinorUnits 可选可用现金；为 {@code null} 时只计算单笔预占，不反推最大可买
     */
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

  private static String quoted(String value) {
    StringBuilder output = new StringBuilder(value.length() + 2).append('"');
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      switch (character) {
        case '"':
          output.append("\\\"");
          break;
        case '\\':
          output.append("\\\\");
          break;
        case '\b':
          output.append("\\b");
          break;
        case '\f':
          output.append("\\f");
          break;
        case '\n':
          output.append("\\n");
          break;
        case '\r':
          output.append("\\r");
          break;
        case '\t':
          output.append("\\t");
          break;
        default:
          if (character < 0x20) {
            output.append(
                String.format(java.util.Locale.ROOT, "\\u%04x", Integer.valueOf(character)));
          } else {
            output.append(character);
          }
      }
    }
    return output.append('"').toString();
  }
}
