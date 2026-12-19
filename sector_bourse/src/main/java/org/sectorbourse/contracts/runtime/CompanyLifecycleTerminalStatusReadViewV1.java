/*
 * 职责：承载 Rust 已计算的单标的生命周期与终止就绪只读结果。
 * 边界：只保存并校验 Rust 输出，不在 Java 中汇总持仓、订单或推导终止状态。
 * 失败语义：字段组合、计数或标志不一致时拒绝构造。
 */
package org.sectorbourse.contracts.runtime;

import java.util.Objects;
import java.util.OptionalLong;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;

/** Rust 已计算的公司生命周期终止就绪不可变只读载体。 */
public final class CompanyLifecycleTerminalStatusReadViewV1 {
  private final String instrumentId;
  private final InstrumentStatus instrumentStatus;
  private final InstrumentAvailability availability;
  private final Long positionUnits;
  private final long activeOrderCount;
  private final boolean normallyTradable;
  private final boolean terminationPending;
  private final Boolean hasResidualPosition;
  private final Boolean blockedByActiveOrders;
  private final Boolean cashSettlementReady;
  private final Boolean noResidualPosition;
  private final boolean settled;

  /** 创建经 Rust 结果一致性校验的生命周期终止就绪视图。 */
  public CompanyLifecycleTerminalStatusReadViewV1(
      String instrumentId,
      InstrumentStatus instrumentStatus,
      InstrumentAvailability availability,
      Long positionUnits,
      long activeOrderCount,
      boolean normallyTradable,
      boolean terminationPending,
      Boolean hasResidualPosition,
      Boolean blockedByActiveOrders,
      Boolean cashSettlementReady,
      Boolean noResidualPosition,
      boolean settled) {
    String normalizedInstrumentId = Objects.requireNonNull(instrumentId, "instrumentId").trim();
    if (normalizedInstrumentId.isEmpty()) {
      throw new IllegalArgumentException("instrumentId must not be blank");
    }
    if (activeOrderCount < 0L) {
      throw new IllegalArgumentException("activeOrderCount must be non-negative");
    }
    InstrumentStatus checkedInstrumentStatus =
        Objects.requireNonNull(instrumentStatus, "instrumentStatus");
    InstrumentAvailability checkedAvailability =
        Objects.requireNonNull(availability, "availability");
    boolean expectedNormallyTradable =
        checkedInstrumentStatus == InstrumentStatus.ACTIVE
            && checkedAvailability == InstrumentAvailability.TRADABLE;
    boolean expectedTerminationPending =
        checkedInstrumentStatus == InstrumentStatus.DELIST_PENDING
            || checkedInstrumentStatus == InstrumentStatus.TERMINATION_PENDING;
    boolean expectedSettled = checkedInstrumentStatus == InstrumentStatus.SETTLED;
    if (normallyTradable != expectedNormallyTradable
        || terminationPending != expectedTerminationPending
        || settled != expectedSettled) {
      throw new IllegalArgumentException("lifecycle flags disagree with status and availability");
    }
    boolean flagsPresent =
        hasResidualPosition != null
            && blockedByActiveOrders != null
            && cashSettlementReady != null
            && noResidualPosition != null;
    boolean anyFlagPresent =
        hasResidualPosition != null
            || blockedByActiveOrders != null
            || cashSettlementReady != null
            || noResidualPosition != null;
    if (positionUnits == null) {
      if (anyFlagPresent) {
        throw new IllegalArgumentException("unavailable position must not derive residual flags");
      }
    } else {
      if (positionUnits.longValue() < 0L || !flagsPresent) {
        throw new IllegalArgumentException("known position requires non-negative derived flags");
      }
      boolean expectedResidual = expectedTerminationPending && positionUnits.longValue() > 0L;
      boolean expectedBlocked = expectedResidual && activeOrderCount > 0L;
      boolean expectedReady = expectedResidual && activeOrderCount == 0L;
      boolean expectedNoResidual = expectedTerminationPending && positionUnits.longValue() == 0L;
      if (hasResidualPosition.booleanValue() != expectedResidual
          || blockedByActiveOrders.booleanValue() != expectedBlocked
          || cashSettlementReady.booleanValue() != expectedReady
          || noResidualPosition.booleanValue() != expectedNoResidual) {
        throw new IllegalArgumentException(
            "residual position flags disagree with committed counts");
      }
    }
    this.instrumentId = normalizedInstrumentId;
    this.instrumentStatus = checkedInstrumentStatus;
    this.availability = checkedAvailability;
    this.positionUnits = positionUnits;
    this.activeOrderCount = activeOrderCount;
    this.normallyTradable = normallyTradable;
    this.terminationPending = terminationPending;
    this.hasResidualPosition = hasResidualPosition;
    this.blockedByActiveOrders = blockedByActiveOrders;
    this.cashSettlementReady = cashSettlementReady;
    this.noResidualPosition = noResidualPosition;
    this.settled = settled;
  }

  public String instrumentId() {
    return instrumentId;
  }

  public InstrumentStatus instrumentStatus() {
    return instrumentStatus;
  }

  public InstrumentAvailability availability() {
    return availability;
  }

  public OptionalLong positionUnits() {
    return positionUnits == null
        ? OptionalLong.empty()
        : OptionalLong.of(positionUnits.longValue());
  }

  public long activeOrderCount() {
    return activeOrderCount;
  }

  public boolean normallyTradable() {
    return normallyTradable;
  }

  public boolean terminationPending() {
    return terminationPending;
  }

  public boolean hasResidualPosition() {
    return Boolean.TRUE.equals(hasResidualPosition);
  }

  public boolean blockedByActiveOrders() {
    return Boolean.TRUE.equals(blockedByActiveOrders);
  }

  public boolean cashSettlementReady() {
    return Boolean.TRUE.equals(cashSettlementReady);
  }

  public boolean noResidualPosition() {
    return Boolean.TRUE.equals(noResidualPosition);
  }

  public boolean settled() {
    return settled;
  }
}
