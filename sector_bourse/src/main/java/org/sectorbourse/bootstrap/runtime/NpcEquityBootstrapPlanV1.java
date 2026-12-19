/*
 * 职责：保存按工具排序的 NPC 股票 bootstrap 选择和 canonical 计划哈希。
 * 边界：选择不可变且工具唯一；缺少主选择、重复工具或无效证据哈希时拒绝构造。
 */
package org.sectorbourse.bootstrap.runtime;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.equity.EquityInstrumentLinkV1;
import org.sectorbourse.contracts.market.MarketLiquidityPolicyV1;
import org.sectorbourse.contracts.market.Price;

/** 全新 NPC 股票 bootstrap 的不可变计划，按工具身份排序。 */
public final class NpcEquityBootstrapPlanV1 {
  private static final String HASH_DOMAIN = "SECTOR_BOURSE_NPC_EQUITY_BOOTSTRAP_PLAN_V1";
  private static final Comparator<SelectionV1> SELECTION_ORDER =
      Comparator.comparing(
              (SelectionV1 value) -> Boolean.valueOf(value.fundamentalPriceAvailable()))
          .reversed()
          .thenComparing(SelectionV1::instrumentId)
          .thenComparing(SelectionV1::companyId);

  private final List<SelectionV1> selections;
  private final String planHash;

  /**
   * 创建一份已验证 bootstrap 计划。
   *
   * @param selections 不可变公司到工具选择
   * @throws NullPointerException 列表或元素为 {@code null} 时抛出
   * @throws IllegalArgumentException 两个选择使用同一工具时抛出
   */
  public NpcEquityBootstrapPlanV1(List<SelectionV1> selections) {
    Objects.requireNonNull(selections, "selections");
    List<SelectionV1> copied = new ArrayList<SelectionV1>(selections.size());
    for (SelectionV1 selection : selections) {
      copied.add(Objects.requireNonNull(selection, "selection"));
    }
    Collections.sort(copied, SELECTION_ORDER);
    for (int index = 1; index < copied.size(); index++) {
      if (copied.get(index - 1).instrumentId().equals(copied.get(index).instrumentId())) {
        throw new IllegalArgumentException("bootstrap plan contains a duplicate instrument");
      }
    }
    this.selections = Collections.unmodifiableList(copied);
    List<String> hashes = new ArrayList<String>(copied.size());
    for (SelectionV1 selection : copied) {
      hashes.add(selection.selectionHash());
    }
    this.planHash =
        SessionRuntimeDigest.sha256(HASH_DOMAIN, hashes.toArray(new String[hashes.size()]));
  }

  /**
   * 返回确定性选择列表。
   *
   * @return 按工具身份排序的不可变选择
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The list is unmodifiable and every selection is immutable.")
  public List<SelectionV1> selections() {
    return selections;
  }

  /**
   * 返回第一个被选中的股票。
   *
   * @return 主选择
   * @throws IllegalStateException 未找到合资格公司时抛出
   */
  public SelectionV1 primary() {
    if (selections.isEmpty()) {
      throw new IllegalStateException("no eligible NPC equity is available for bootstrap");
    }
    return selections.get(0);
  }

  /**
   * 返回计划是否至少包含一只股票。
   *
   * @return 存在主选择时为 {@code true}
   */
  public boolean hasSelection() {
    return !selections.isEmpty();
  }

  /**
   * 返回 canonical 计划哈希。
   *
   * @return 小写 SHA-256 摘要
   */
  public String planHash() {
    return planHash;
  }

  /** 一条 NPC 股票 bootstrap 证据的不可变记录。 */
  public static final class SelectionV1 {
    private static final String HASH_DOMAIN = "SECTOR_BOURSE_NPC_EQUITY_BOOTSTRAP_SELECTION_V1";

    private final EquityInstrumentLinkV1 instrument;
    private final Price referencePrice;
    private final long sharesOutstandingUnits;
    private final MarketLiquidityPolicyV1 liquidityPolicy;
    private final boolean fundamentalPriceAvailable;
    private final String companyEvidenceHash;
    private final String valuationEvidenceHash;
    private final String selectionHash;

    /**
     * 创建一条已验证 bootstrap 选择。
     *
     * @param instrument 公司到工具链接
     * @param referencePrice 正初始参考价
     * @param sharesOutstandingUnits 正确定性 bootstrap 股数
     * @param liquidityPolicy 单只股票的确定性流动性策略
     * @param fundamentalPriceAvailable 参考价是否来自基本面估值
     * @param companyEvidenceHash canonical 生命周期证据哈希
     * @param valuationEvidenceHash canonical 估值证据哈希
     * @throws IllegalArgumentException 股数、价格或证据哈希非法时抛出
     */
    public SelectionV1(
        EquityInstrumentLinkV1 instrument,
        Price referencePrice,
        long sharesOutstandingUnits,
        MarketLiquidityPolicyV1 liquidityPolicy,
        boolean fundamentalPriceAvailable,
        String companyEvidenceHash,
        String valuationEvidenceHash) {
      this.instrument = Objects.requireNonNull(instrument, "instrument");
      this.referencePrice = Objects.requireNonNull(referencePrice, "referencePrice");
      if (sharesOutstandingUnits <= 0L) {
        throw new IllegalArgumentException("sharesOutstandingUnits must be positive");
      }
      this.sharesOutstandingUnits = sharesOutstandingUnits;
      this.liquidityPolicy = Objects.requireNonNull(liquidityPolicy, "liquidityPolicy");
      this.fundamentalPriceAvailable = fundamentalPriceAvailable;
      this.companyEvidenceHash = requireSha256(companyEvidenceHash, "companyEvidenceHash");
      this.valuationEvidenceHash = requireSha256(valuationEvidenceHash, "valuationEvidenceHash");
      this.selectionHash =
          SessionRuntimeDigest.sha256(
              HASH_DOMAIN,
              instrumentId(),
              companyId(),
              Long.toString(referencePrice.raw()),
              Long.toString(sharesOutstandingUnits),
              Long.toString(liquidityPolicy.dailyLiquidityRate().ppm()),
              Long.toString(liquidityPolicy.totalSpreadRate().ppm()),
              Long.toString(liquidityPolicy.maximumDailyVolumeUnits()),
              Boolean.toString(fundamentalPriceAvailable),
              this.companyEvidenceHash,
              this.valuationEvidenceHash);
    }

    /** 返回公司到工具的不可变链接。 不变量：公司身份、市场归属和工具规格必须闭合。 不得用显示名称替代稳定身份。 */
    public EquityInstrumentLinkV1 instrument() {
      return instrument;
    }

    /** 返回稳定公司身份。 不变量：与 instrument link 中公司完全一致。 用途：bootstrap 去重和诊断。 */
    public String companyId() {
      return instrument.company().companyId();
    }

    /** 返回稳定工具身份。 不变量：计划内唯一，并决定选择排序。 不得因公司名称变化而改变。 */
    public String instrumentId() {
      return instrument.instrumentSpec().instrumentId();
    }

    /** 返回初始参考价。 单位：Price raw。 不变量：严格为正且来源由 fundamental 标志说明。 */
    public Price referencePrice() {
      return referencePrice;
    }

    /** 返回 bootstrap 流通股数。 单位：Quantity units。 范围：严格为正，并参与 selection hash。 */
    public long sharesOutstandingUnits() {
      return sharesOutstandingUnits;
    }

    /** 返回该股票独有的换手率、内部参与率和价差策略。 */
    public MarketLiquidityPolicyV1 liquidityPolicy() {
      return liquidityPolicy;
    }

    /** 返回参考价是否来自基本面估值。 true 表示有可用估值 mark；false 必须按 fallback 明示。 不得把 fallback 展示为已验证公允价值。 */
    public boolean fundamentalPriceAvailable() {
      return fundamentalPriceAvailable;
    }

    /** 返回公司生命周期证据哈希。 格式：64 位小写 SHA-256。 不变量：用于证明上市身份和状态来源。 */
    public String companyEvidenceHash() {
      return companyEvidenceHash;
    }

    /** 返回估值证据哈希。 格式：64 位小写 SHA-256。 不变量：与 reference price 和 fundamental 标志闭合。 */
    public String valuationEvidenceHash() {
      return valuationEvidenceHash;
    }

    /** 返回单条选择的 canonical 哈希。 格式：64 位小写 SHA-256。 任一选择字段变化都必须改变该值。 */
    public String selectionHash() {
      return selectionHash;
    }

    private static String requireSha256(String value, String label) {
      Objects.requireNonNull(value, label);
      if (value.length() != 64) {
        throw new IllegalArgumentException(label + " must be a SHA-256 value");
      }
      for (int index = 0; index < value.length(); index++) {
        char character = value.charAt(index);
        if (!((character >= '0' && character <= '9') || (character >= 'a' && character <= 'f'))) {
          throw new IllegalArgumentException(label + " must be a lower-case SHA-256 value");
        }
      }
      return value;
    }
  }
}
