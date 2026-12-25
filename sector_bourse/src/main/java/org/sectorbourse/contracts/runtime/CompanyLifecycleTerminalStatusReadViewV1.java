/*
 * 职责：承载 Rust 与 ABI156 投影的单标的生命周期和终止就绪只读结果。
 * 边界：Java 仅映射不可变输出字段，不汇总持仓、订单或推导终止状态，也不重复领域校验。
 * 失败语义：字段组合、计数与标志一致性由 Rust 权威投影保证；本类仅拒绝空引用。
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

  /** 保存 Rust 投影的生命周期终止就绪字段。 */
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
    this.instrumentId = Objects.requireNonNull(instrumentId, "instrumentId");
    this.instrumentStatus = Objects.requireNonNull(instrumentStatus, "instrumentStatus");
    this.availability = Objects.requireNonNull(availability, "availability");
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
