/*
 * 职责：承载 Stage 5 止盈、GTD、OCO 和移动止损的不可变客户端参数。
 * 边界：只做字段组合校验，不实现触发、预占或账本；最终语义由 Rust 订单 owner 校验。
 */
package org.sectorbourse.contracts.order;

import java.util.Objects;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;

/** 高级订单条款。 */
public final class AdvancedOrderSpecV1 {
  /** 高级条件类型；空表示只承载 GTD 或 OCO 关系。 */
  public enum Kind {
    /** 止盈。 */
    TAKE_PROFIT,
    /** 移动止损。 */
    TRAILING_STOP
  }

  private final Kind kind;
  private final Long expiresAtMoment;
  private final String ocoGroupId;
  private final TrailingStopParameters trailing;

  private AdvancedOrderSpecV1(
      Kind kind, Long expiresAtMoment, String ocoGroupId, TrailingStopParameters trailing) {
    if (kind == null && expiresAtMoment == null && ocoGroupId == null) {
      throw new IllegalArgumentException("advanced order parameters cannot all be absent");
    }
    if ((kind == Kind.TRAILING_STOP) != (trailing != null)) {
      throw new IllegalArgumentException(
          "trailing parameters are required exactly for TRAILING_STOP");
    }
    if (expiresAtMoment != null && expiresAtMoment.longValue() < 0L) {
      throw new IllegalArgumentException("expiresAtMoment must be non-negative");
    }
    this.kind = kind;
    this.expiresAtMoment = expiresAtMoment;
    this.ocoGroupId = requireOptionalIdentifier(ocoGroupId, "ocoGroupId");
    this.trailing = trailing;
  }

  /** 创建普通 GTD 条款。 */
  public static AdvancedOrderSpecV1 gtd(long expiresAtMoment) {
    return new AdvancedOrderSpecV1(null, Long.valueOf(expiresAtMoment), null, null);
  }

  /** 创建止盈条款。 */
  public static AdvancedOrderSpecV1 takeProfit(Long expiresAtMoment, String ocoGroupId) {
    return new AdvancedOrderSpecV1(Kind.TAKE_PROFIT, expiresAtMoment, ocoGroupId, null);
  }

  /** 创建移动止损条款。 */
  public static AdvancedOrderSpecV1 trailingStop(
      TrailingStopParameters parameters, Long expiresAtMoment, String ocoGroupId) {
    return new AdvancedOrderSpecV1(
        Kind.TRAILING_STOP, expiresAtMoment, ocoGroupId, Objects.requireNonNull(parameters));
  }

  /** 创建 OCO 的基础止损腿。 */
  public static AdvancedOrderSpecV1 ocoBasicStop(String ocoGroupId, Long expiresAtMoment) {
    return new AdvancedOrderSpecV1(
        null, expiresAtMoment, requireOptionalIdentifier(ocoGroupId, "ocoGroupId"), null);
  }

  /** 返回高级类型。 */
  public Kind kind() {
    return kind;
  }

  /** 返回明确 GTD 到期时刻。 */
  public Long expiresAtMoment() {
    return expiresAtMoment;
  }

  /** 返回 OCO 组身份。 */
  public String ocoGroupId() {
    return ocoGroupId;
  }

  /** 返回移动止损参数。 */
  public TrailingStopParameters trailing() {
    return trailing;
  }

  private static String requireOptionalIdentifier(String value, String label) {
    if (value == null) {
      return null;
    }
    String checked = value.trim();
    if (checked.isEmpty() || checked.length() > 128) {
      throw new IllegalArgumentException(label + " must be a bounded non-empty identifier");
    }
    if (!checked.equals(value) || !checked.matches("[\\x21-\\x7e]+")) {
      throw new IllegalArgumentException(label + " must be visible ASCII without spaces");
    }
    return checked;
  }

  /** 移动止损参数。 */
  public static final class TrailingStopParameters {
    private final Price activationPrice;
    private final RateBps trailingDistanceBps;
    private final RateBps minimumStepBps;

    /** 创建移动止损参数。 */
    public TrailingStopParameters(
        Price activationPrice, RateBps trailingDistanceBps, RateBps minimumStepBps) {
      this.activationPrice = Objects.requireNonNull(activationPrice, "activationPrice");
      this.trailingDistanceBps = Objects.requireNonNull(trailingDistanceBps, "trailingDistanceBps");
      this.minimumStepBps = Objects.requireNonNull(minimumStepBps, "minimumStepBps");
      if (trailingDistanceBps.minorUnits() <= 0L
          || trailingDistanceBps.minorUnits() >= 100_000_000L
          || minimumStepBps.minorUnits() < 0L
          || minimumStepBps.minorUnits() >= 100_000_000L) {
        throw new IllegalArgumentException(
            "trailing rates must be in [0, 100%) with positive distance");
      }
    }

    /** 返回激活参考价。 */
    public Price activationPrice() {
      return activationPrice;
    }

    /** 返回回撤/回升距离。 */
    public RateBps trailingDistanceBps() {
      return trailingDistanceBps;
    }

    /** 返回最小推进步长。 */
    public RateBps minimumStepBps() {
      return minimumStepBps;
    }
  }
}
