// 不可变的已提交投资组合估值读取结果，承载状态、快照与不可用原因三选一的载荷。
// 不变量：状态为可用时快照非空且原因码为空；状态为不可用时快照为空且原因码非空，构造时强制校验。
// 工厂方法 available 与 unavailable 是唯一创建入口，禁止构造出同时携带快照与原因码的混合载荷。

package org.sectorbourse.contracts.account;

import java.util.Objects;
import java.util.Optional;

/** 一次已提交投资组合估值读取的结构化结果。 */
public final class PortfolioValuationResultV1 {
  private final PortfolioValuationStatusV1 status;
  private final PortfolioValuationSnapshotV1 snapshot;
  private final PortfolioValuationReasonCodeV1 reasonCode;

  private PortfolioValuationResultV1(
      PortfolioValuationStatusV1 status,
      PortfolioValuationSnapshotV1 snapshot,
      PortfolioValuationReasonCodeV1 reasonCode) {
    this.status = Objects.requireNonNull(status, "status");
    this.snapshot = snapshot;
    this.reasonCode = reasonCode;
    boolean available = status == PortfolioValuationStatusV1.AVAILABLE;
    if (available != (snapshot != null && reasonCode == null)
        || (!available && (snapshot != null || reasonCode == null))) {
      throw new IllegalArgumentException("portfolio valuation result has an invalid payload");
    }
  }

  /**
   * 创建一个可用结果。
   *
   * @param snapshot 已完成的已提交估值
   * @return 可用结果
   */
  public static PortfolioValuationResultV1 available(PortfolioValuationSnapshotV1 snapshot) {
    return new PortfolioValuationResultV1(
        PortfolioValuationStatusV1.AVAILABLE, Objects.requireNonNull(snapshot, "snapshot"), null);
  }

  /**
   * 创建一个不可用结果。
   *
   * @param reasonCode 稳定的不可用原因
   * @return 不可用结果
   */
  public static PortfolioValuationResultV1 unavailable(PortfolioValuationReasonCodeV1 reasonCode) {
    return new PortfolioValuationResultV1(
        PortfolioValuationStatusV1.VALUATION_UNAVAILABLE,
        null,
        Objects.requireNonNull(reasonCode, "reasonCode"));
  }

  /**
   * 返回结果状态。
   *
   * @return 估值状态
   */
  public PortfolioValuationStatusV1 status() {
    return status;
  }

  /**
   * 可用时返回完整快照。
   *
   * @return 可选的完整快照
   */
  public Optional<PortfolioValuationSnapshotV1> snapshot() {
    return Optional.ofNullable(snapshot);
  }

  /**
   * 不可用时返回稳定原因。
   *
   * @return 可选的不可用原因
   */
  public Optional<PortfolioValuationReasonCodeV1> reasonCode() {
    return Optional.ofNullable(reasonCode);
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof PortfolioValuationResultV1)) {
      return false;
    }
    PortfolioValuationResultV1 that = (PortfolioValuationResultV1) other;
    return status == that.status
        && Objects.equals(snapshot, that.snapshot)
        && reasonCode == that.reasonCode;
  }

  @Override
  public int hashCode() {
    return Objects.hash(status, snapshot, reasonCode);
  }
}
