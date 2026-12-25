/*
 * 职责：承载 Rust 与 ABI156 投影的账户风险持仓顺序、风险订单计数和借券合同摘要。
 * 边界：Java 仅映射 Rust 输出字段，不重新排序、筛选、计算风险或借券状态。
 * 失败语义：持仓排列、非负计数与借券可用性一致性由 Rust 投影保证；本类仅做非空检查和防御性拷贝。
 */
package org.sectorbourse.contracts.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.risk.StockBorrowContractViewV1;
import org.sectorbourse.contracts.risk.StockBorrowPoolViewV1;
import org.sectorbourse.contracts.risk.StockRiskPositionValuationV1;
import org.sectorbourse.contracts.risk.StockRiskReasonCodeV1;
import org.sectorbourse.contracts.risk.StockRiskResultV1;
import org.sectorbourse.contracts.risk.StockRiskSnapshotV1;

/** Rust 已计算的风险账户只读投影。 */
public final class RiskAccountProjectionReadViewV1 {
  private final StockRiskResultV1 riskResult;
  private final List<StockRiskPositionValuationV1> riskPositions;
  private final List<StockBorrowPoolViewV1> borrowPools;
  private final List<StockBorrowContractViewV1> borrowContracts;
  private final boolean borrowDataUnavailable;
  private final long activeRiskOrderCount;
  private final long recalledContractCount;
  private final long buyInRequiredContractCount;

  /** 保存 Rust 投影的风险账户只读字段。 */
  public RiskAccountProjectionReadViewV1(
      StockRiskResultV1 riskResult,
      List<StockRiskPositionValuationV1> riskPositions,
      List<StockBorrowPoolViewV1> borrowPools,
      List<StockBorrowContractViewV1> borrowContracts,
      boolean borrowDataUnavailable,
      long activeRiskOrderCount,
      long recalledContractCount,
      long buyInRequiredContractCount) {
    this.riskResult = Objects.requireNonNull(riskResult, "riskResult");
    Objects.requireNonNull(riskPositions, "riskPositions");
    Objects.requireNonNull(borrowPools, "borrowPools");
    Objects.requireNonNull(borrowContracts, "borrowContracts");
    List<StockRiskPositionValuationV1> copiedPositions =
        new ArrayList<StockRiskPositionValuationV1>(riskPositions.size());
    for (StockRiskPositionValuationV1 position : riskPositions) {
      copiedPositions.add(Objects.requireNonNull(position, "riskPosition"));
    }
    List<StockBorrowPoolViewV1> copiedPools =
        new ArrayList<StockBorrowPoolViewV1>(borrowPools.size());
    for (StockBorrowPoolViewV1 pool : borrowPools) {
      copiedPools.add(Objects.requireNonNull(pool, "borrowPool"));
    }
    List<StockBorrowContractViewV1> copiedContracts =
        new ArrayList<StockBorrowContractViewV1>(borrowContracts.size());
    for (StockBorrowContractViewV1 contract : borrowContracts) {
      copiedContracts.add(Objects.requireNonNull(contract, "borrowContract"));
    }
    this.riskPositions = Collections.unmodifiableList(copiedPositions);
    this.borrowPools = Collections.unmodifiableList(copiedPools);
    this.borrowContracts = Collections.unmodifiableList(copiedContracts);
    this.borrowDataUnavailable = borrowDataUnavailable;
    this.activeRiskOrderCount = activeRiskOrderCount;
    this.recalledContractCount = recalledContractCount;
    this.buyInRequiredContractCount = buyInRequiredContractCount;
  }

  /** 返回同一 Rust 风险结果。 */
  public Optional<StockRiskSnapshotV1> riskSnapshot() {
    return riskResult.snapshot();
  }

  /** 返回风险不可用原因；风险可用时为空。 */
  public Optional<StockRiskReasonCodeV1> unavailableReason() {
    return riskResult.reasonCode();
  }

  /** 返回 Rust 已按保证金优先级排序的风险持仓。 */
  public List<StockRiskPositionValuationV1> riskPositions() {
    return riskPositions;
  }

  /** 返回所选标的的 Rust 借券池视图。 */
  public List<StockBorrowPoolViewV1> borrowPools() {
    return borrowPools;
  }

  /** 返回 Rust 已按合同风险优先级排序的借券合同。 */
  public List<StockBorrowContractViewV1> borrowContracts() {
    return borrowContracts;
  }

  /** 判断同一操作的借券数据是否显式不可用。 */
  public boolean borrowDataUnavailable() {
    return borrowDataUnavailable;
  }

  /** 返回活动风险订单数量。 */
  public long activeRiskOrderCount() {
    return activeRiskOrderCount;
  }

  /** 返回已召回但尚未进入强制买券的合同数量。 */
  public long recalledContractCount() {
    return recalledContractCount;
  }

  /** 返回处于 BUY_IN_REQUIRED 的合同数量。 */
  public long buyInRequiredContractCount() {
    return buyInRequiredContractCount;
  }
}
