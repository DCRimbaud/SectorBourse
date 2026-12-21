/*
 * 职责：保存 Rust 已排序、去重并计算哈希的 NPC 股票 bootstrap 计划和单条选择。
 * 边界：Java 只做不可变 DTO 映射；不再排序、不检查跨条重复、不计算选择或计划哈希。
 * 失败语义：缺失字段、非法股数或非规范 SHA-256 文本在协议重建时拒绝。
 * 最近修改：2026-12-21。
 */
package org.sectorbourse.contracts.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.equity.EquityInstrumentLinkV1;
import org.sectorbourse.contracts.market.MarketLiquidityPolicyV1;
import org.sectorbourse.contracts.market.Price;

/** Rust 产出的不可变 NPC 股票 bootstrap 计划。 */
public final class NpcEquityBootstrapPlanV1 {
  private final List<SelectionV1> selections;
  private final String planHash;

  /** 原样复制 Rust 已排序的选择列表和计划哈希。 */
  public NpcEquityBootstrapPlanV1(List<SelectionV1> selections, String planHash) {
    Objects.requireNonNull(selections, "selections");
    List<SelectionV1> copied = new ArrayList<SelectionV1>(selections.size());
    for (SelectionV1 selection : selections) {
      copied.add(Objects.requireNonNull(selection, "selection"));
    }
    this.selections = Collections.unmodifiableList(copied);
    this.planHash = requireSha256(planHash, "planHash");
  }

  /** 返回 Rust 顺序的选择列表。 */
  public List<SelectionV1> selections() {
    return selections;
  }

  /** 返回计划是否至少包含一条选择。 */
  public boolean hasSelection() {
    return !selections.isEmpty();
  }

  /** 返回首条选择；空计划由 Rust 约定为无主选择。 */
  public SelectionV1 primary() {
    if (selections.isEmpty()) {
      throw new IllegalStateException("no eligible NPC equity is available for bootstrap");
    }
    return selections.get(0);
  }

  /** 返回 Rust 计算并校验过的计划规范哈希。 */
  public String planHash() {
    return planHash;
  }

  /** 一条 NPC 股票 bootstrap 选择的不可变只读记录。 */
  public static final class SelectionV1 {
    private final EquityInstrumentLinkV1 instrument;
    private final Price referencePrice;
    private final long sharesOutstandingUnits;
    private final MarketLiquidityPolicyV1 liquidityPolicy;
    private final boolean fundamentalPriceAvailable;
    private final String companyEvidenceHash;
    private final String valuationEvidenceHash;
    private final String selectionHash;

    /** 原样保存 Rust 已计算的单条选择证据。 */
    public SelectionV1(
        EquityInstrumentLinkV1 instrument,
        Price referencePrice,
        long sharesOutstandingUnits,
        MarketLiquidityPolicyV1 liquidityPolicy,
        boolean fundamentalPriceAvailable,
        String companyEvidenceHash,
        String valuationEvidenceHash,
        String selectionHash) {
      this.instrument = Objects.requireNonNull(instrument, "instrument");
      this.referencePrice = Objects.requireNonNull(referencePrice, "referencePrice");
      this.sharesOutstandingUnits = sharesOutstandingUnits;
      this.liquidityPolicy = Objects.requireNonNull(liquidityPolicy, "liquidityPolicy");
      this.fundamentalPriceAvailable = fundamentalPriceAvailable;
      this.companyEvidenceHash = requireSha256(companyEvidenceHash, "companyEvidenceHash");
      this.valuationEvidenceHash = requireSha256(valuationEvidenceHash, "valuationEvidenceHash");
      this.selectionHash = requireSha256(selectionHash, "selectionHash");
    }

    /** 返回公司到工具的链接。 */
    public EquityInstrumentLinkV1 instrument() {
      return instrument;
    }

    /** 返回稳定公司身份。 */
    public String companyId() {
      return instrument.company().companyId();
    }

    /** 返回稳定股票工具身份。 */
    public String instrumentId() {
      return instrument.instrumentSpec().instrumentId();
    }

    /** 返回初始参考价。 */
    public Price referencePrice() {
      return referencePrice;
    }

    /** 返回 bootstrap 股数。 */
    public long sharesOutstandingUnits() {
      return sharesOutstandingUnits;
    }

    /** 返回每日流动性策略。 */
    public MarketLiquidityPolicyV1 liquidityPolicy() {
      return liquidityPolicy;
    }

    /** 返回参考价是否来自可用基本面 mark。 */
    public boolean fundamentalPriceAvailable() {
      return fundamentalPriceAvailable;
    }

    /** 返回公司生命周期证据哈希。 */
    public String companyEvidenceHash() {
      return companyEvidenceHash;
    }

    /** 返回估值证据哈希。 */
    public String valuationEvidenceHash() {
      return valuationEvidenceHash;
    }

    /** 返回 Rust 计算的单条选择规范哈希。 */
    public String selectionHash() {
      return selectionHash;
    }
  }

  private static String requireSha256(String value, String field) {
    Objects.requireNonNull(value, field);
    if (!value.matches("[0-9a-f]{64}")) {
      throw new IllegalArgumentException(field + " must be a lower-case SHA-256 hash");
    }
    return value;
  }
}
