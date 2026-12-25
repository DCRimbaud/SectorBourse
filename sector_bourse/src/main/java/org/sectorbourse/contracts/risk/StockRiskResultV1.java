/*
 * 职责：承载 Rust 股票风险评估的封闭结果 DTO。
 * 边界：Java 只映射可用快照或稳定不可用原因，不重新推导风险状态或结果配对。
 */
package org.sectorbourse.contracts.risk;

import java.util.Objects;
import java.util.Optional;

/**
 * 一次股票风险评估的封闭结果。
 *
 * <p>恰好只有一个载荷有效：可用的结果包含完整快照，而 不可用的结果包含稳定的原因代码。这防止调用方在过期标记或算术溢出后读取部分 总计。
 */
public final class StockRiskResultV1 {
  /** 结果的可用性。 */
  public enum Status {
    /** 完整快照可用。 */
    AVAILABLE,

    /** 评估无法产生可信的快照。 */
    UNAVAILABLE
  }

  private final Status status;
  private final StockRiskSnapshotV1 snapshot;
  private final StockRiskReasonCodeV1 reasonCode;

  private StockRiskResultV1(
      Status status, StockRiskSnapshotV1 snapshot, StockRiskReasonCodeV1 reasonCode) {
    this.status = Objects.requireNonNull(status, "status");
    this.snapshot = snapshot;
    this.reasonCode = reasonCode;
  }

  /**
   * 创建一个可用的结果。
   *
   * @param snapshot 完整风险快照
   * @return 可用结果
   */
  public static StockRiskResultV1 available(StockRiskSnapshotV1 snapshot) {
    return new StockRiskResultV1(
        Status.AVAILABLE, Objects.requireNonNull(snapshot, "snapshot"), null);
  }

  /**
   * 创建一个不可用的结果。
   *
   * @param reasonCode 稳定的不可用原因
   * @return 不可用结果
   */
  public static StockRiskResultV1 unavailable(StockRiskReasonCodeV1 reasonCode) {
    return new StockRiskResultV1(
        Status.UNAVAILABLE, null, Objects.requireNonNull(reasonCode, "reasonCode"));
  }

  /**
   * 返回结果状态。
   *
   * @return 可用性状态
   */
  public Status status() {
    return status;
  }

  /**
   * 可用时返回快照。
   *
   * @return 可选的风险快照
   */
  public Optional<StockRiskSnapshotV1> snapshot() {
    return Optional.ofNullable(snapshot);
  }

  /**
   * 不可用时返回原因。
   *
   * @return 可选的原因代码
   */
  public Optional<StockRiskReasonCodeV1> reasonCode() {
    return Optional.ofNullable(reasonCode);
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof StockRiskResultV1)) {
      return false;
    }
    StockRiskResultV1 that = (StockRiskResultV1) other;
    return status == that.status
        && Objects.equals(snapshot, that.snapshot)
        && reasonCode == that.reasonCode;
  }

  @Override
  public int hashCode() {
    return Objects.hash(status, snapshot, reasonCode);
  }
}
