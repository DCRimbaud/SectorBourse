/*
 * 职责：组合 Rust 公司财务投影、可选估值缺口与信号平衡，作为只读结果。
 * 边界：Java 仅持有已完成投影的值对象，不执行计算、格式化、状态修改或重复一致性校验。
 * 失败语义：组成部分一致性由 Rust 投影保证；本类仅拒绝空引用。
 */
package org.sectorbourse.contracts.runtime;

import java.util.Objects;
import java.util.Optional;

/** 公司页单次 Rust 只读查询的组合结果。 */
public final class CompanyValuationReadViewV1 {
  /** 公开信号与基本面单日收敛形成的公司方向权重。 */
  public static final class SignalBalanceV1 {
    private final long bullishWeightRaw;
    private final long bearishWeightRaw;
    private final int bullishSignalCount;
    private final int bearishSignalCount;
    private final int neutralSignalCount;
    private final int activeSignalCount;
    private final boolean valuationAvailable;
    private final long valuationContributionRaw;

    /** 保存 Rust 计算的信号方向权重与可用性结果。 */
    public SignalBalanceV1(
        long bullishWeightRaw,
        long bearishWeightRaw,
        int bullishSignalCount,
        int bearishSignalCount,
        int neutralSignalCount,
        int activeSignalCount,
        boolean valuationAvailable,
        long valuationContributionRaw) {
      this.bullishWeightRaw = bullishWeightRaw;
      this.bearishWeightRaw = bearishWeightRaw;
      this.bullishSignalCount = bullishSignalCount;
      this.bearishSignalCount = bearishSignalCount;
      this.neutralSignalCount = neutralSignalCount;
      this.activeSignalCount = activeSignalCount;
      this.valuationAvailable = valuationAvailable;
      this.valuationContributionRaw = valuationContributionRaw;
    }

    public long bullishWeightRaw() {
      return bullishWeightRaw;
    }

    public long bearishWeightRaw() {
      return bearishWeightRaw;
    }

    public int bullishSignalCount() {
      return bullishSignalCount;
    }

    public int bearishSignalCount() {
      return bearishSignalCount;
    }

    public int neutralSignalCount() {
      return neutralSignalCount;
    }

    public int activeSignalCount() {
      return activeSignalCount;
    }

    public boolean valuationAvailable() {
      return valuationAvailable;
    }

    public long valuationContributionRaw() {
      return valuationContributionRaw;
    }
  }

  private final CompanyFinancialProjectionReadViewV1 financial;
  private final Optional<CompanyValuationGapReadViewV1> valuationGap;
  private final SignalBalanceV1 signalBalance;

  /** 保存 Rust 投影结果的组合字段。 */
  public CompanyValuationReadViewV1(
      CompanyFinancialProjectionReadViewV1 financial,
      Optional<CompanyValuationGapReadViewV1> valuationGap,
      SignalBalanceV1 signalBalance) {
    this.financial = Objects.requireNonNull(financial, "financial");
    this.valuationGap = Objects.requireNonNull(valuationGap, "valuationGap");
    this.signalBalance = Objects.requireNonNull(signalBalance, "signalBalance");
  }

  public CompanyFinancialProjectionReadViewV1 financial() {
    return financial;
  }

  public Optional<CompanyValuationGapReadViewV1> valuationGap() {
    return valuationGap;
  }

  public SignalBalanceV1 signalBalance() {
    return signalBalance;
  }
}
