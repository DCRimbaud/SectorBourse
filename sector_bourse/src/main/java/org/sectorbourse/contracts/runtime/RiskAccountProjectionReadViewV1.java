/*
 * 职责：承载 Rust 已计算的账户风险持仓顺序、风险订单计数和借券合同摘要。
 * 边界：只保存并校验 Rust 输出，不在 Java 中重新排序、筛选或计算风险与借券状态。
 * 失败语义：持仓排列与风险快照不一致、计数为负或借券失败仍携带数据时拒绝构造。
 */
package org.sectorbourse.contracts.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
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

  /** 创建经 Rust 输出一致性校验的风险账户只读投影。 */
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
    if (activeRiskOrderCount < 0L
        || recalledContractCount < 0L
        || buyInRequiredContractCount < 0L) {
      throw new IllegalArgumentException("risk projection counts must be non-negative");
    }
    List<StockRiskPositionValuationV1> copiedPositions =
        new ArrayList<StockRiskPositionValuationV1>(riskPositions.size());
    Set<String> positionInstruments = new HashSet<String>();
    for (StockRiskPositionValuationV1 position : riskPositions) {
      StockRiskPositionValuationV1 checked = Objects.requireNonNull(position, "riskPosition");
      if (!positionInstruments.add(checked.instrumentId())) {
        throw new IllegalArgumentException("risk position instruments must be unique");
      }
      copiedPositions.add(checked);
    }
    Optional<StockRiskSnapshotV1> snapshot = riskResult.snapshot();
    if (snapshot.isPresent()) {
      if (snapshot.get().positions().size() != copiedPositions.size()) {
        throw new IllegalArgumentException("risk positions do not cover the risk snapshot");
      }
      for (StockRiskPositionValuationV1 position : snapshot.get().positions()) {
        if (!positionInstruments.contains(position.instrumentId())) {
          throw new IllegalArgumentException("risk positions omit a snapshot instrument");
        }
      }
    } else if (!copiedPositions.isEmpty()) {
      throw new IllegalArgumentException("unavailable risk result must not carry positions");
    }
    List<StockBorrowPoolViewV1> copiedPools =
        new ArrayList<StockBorrowPoolViewV1>(borrowPools.size());
    for (StockBorrowPoolViewV1 pool : borrowPools) {
      copiedPools.add(Objects.requireNonNull(pool, "borrowPool"));
    }
    List<StockBorrowContractViewV1> copiedContracts =
        new ArrayList<StockBorrowContractViewV1>(borrowContracts.size());
    Set<String> borrowIds = new HashSet<String>();
    for (StockBorrowContractViewV1 contract : borrowContracts) {
      StockBorrowContractViewV1 checked = Objects.requireNonNull(contract, "borrowContract");
      if (!borrowIds.add(checked.borrowId())) {
        throw new IllegalArgumentException("borrow contract identities must be unique");
      }
      copiedContracts.add(checked);
    }
    if (borrowDataUnavailable
        && (!copiedPools.isEmpty()
            || !copiedContracts.isEmpty()
            || recalledContractCount != 0L
            || buyInRequiredContractCount != 0L)) {
      throw new IllegalArgumentException(
          "unavailable borrow data must not carry pools, contracts or counts");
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
