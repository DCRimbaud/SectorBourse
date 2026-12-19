// 股票风险标价：记录标的、价格、tick、日期和报价哈希。
// 报价必须来自已提交市场证据；过期、未来或哈希不一致的标价不得参与风险计算。
package org.sectorbourse.contracts.risk;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.contracts.market.Price;

/**
 * 用于估算平仓已签署股票头寸成本的不可变价格证据。
 *
 * <p>该标记必须已使用保守的退出方向：多头用买价（bid），空头用卖价（ask）。 缺失与不一致的证据是显式状态而非哨兵价格，因此风险 评估可以失败关闭（fail
 * closed），而不会将缺失的市场数据视为零。
 */
public final class StockRiskMarkV1 {
  /** 该标记的可用性分类。 */
  public enum Status {
    /** 存在经过校验的风险退出价格和完整证据。 */
    AVAILABLE,

    /** 无可用标记。 */
    MISSING,

    /** 市场证据内部不一致。 */
    INCONSISTENT
  }

  private final Status status;
  private final Price riskExitPrice;
  private final long tick;
  private final String evidenceHash;

  private StockRiskMarkV1(Status status, Price riskExitPrice, long tick, String evidenceHash) {
    // 公共工厂负责载荷与状态的一致性；此构造器仅冻结结果。
    this.status = Objects.requireNonNull(status, "status");
    this.riskExitPrice = riskExitPrice;
    this.tick = tick;
    this.evidenceHash = evidenceHash;
  }

  /**
   * 创建一个可用的风险退出标记。
   *
   * @param riskExitPrice 多头用保守买价（bid）或空头用卖价（ask）
   * @param tick 非负的来源市场 tick
   * @param evidenceHash 小写 SHA-256 标记证据
   * @return 可用标记
   * @throws IllegalArgumentException 如果 tick 为负或哈希格式不正确
   */
  public static StockRiskMarkV1 available(Price riskExitPrice, long tick, String evidenceHash) {
    if (tick < 0L) {
      throw new IllegalArgumentException("tick must be non-negative");
    }
    return new StockRiskMarkV1(
        Status.AVAILABLE,
        Objects.requireNonNull(riskExitPrice, "riskExitPrice"),
        tick,
        StockRiskContractText.requireSha256(evidenceHash, "evidenceHash"));
  }

  /**
   * 创建一个缺失标记。
   *
   * @return 缺失标记
   */
  public static StockRiskMarkV1 missing() {
    // 负 tick 是内部表示缺失的哨兵值，绝不会作为有效 tick 暴露。
    return new StockRiskMarkV1(Status.MISSING, null, -1L, null);
  }

  /**
   * 创建一个不一致标记。
   *
   * @return 不一致标记
   */
  public static StockRiskMarkV1 inconsistent() {
    // 不一致证据与缺失证据是不同的，以便调用方可以诊断来源。
    return new StockRiskMarkV1(Status.INCONSISTENT, null, -1L, null);
  }

  /**
   * 返回标记状态。
   *
   * @return 可用性分类
   */
  public Status status() {
    return status;
  }

  /**
   * 返回可选的风险退出价格。
   *
   * @return 可用时的价格
   */
  public Optional<Price> riskExitPrice() {
    return Optional.ofNullable(riskExitPrice);
  }

  /**
   * 返回可选的来源 tick。
   *
   * @return 可用时的 tick
   */
  public OptionalLong tick() {
    return tick < 0L ? OptionalLong.empty() : OptionalLong.of(tick);
  }

  /**
   * 返回可选的标记证据哈希。
   *
   * @return 可用时的哈希
   */
  public Optional<String> evidenceHash() {
    return Optional.ofNullable(evidenceHash);
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof StockRiskMarkV1)) {
      return false;
    }
    StockRiskMarkV1 that = (StockRiskMarkV1) other;
    return status == that.status
        && tick == that.tick
        && Objects.equals(riskExitPrice, that.riskExitPrice)
        && Objects.equals(evidenceHash, that.evidenceHash);
  }

  @Override
  public int hashCode() {
    return Objects.hash(status, riskExitPrice, Long.valueOf(tick), evidenceHash);
  }
}
