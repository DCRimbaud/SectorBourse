/*
 * 职责：声明 NPC bootstrap 市值政策、停产重定价和参考价评估的 Rust 端口。
 * 边界：只承载经校验的只读策略与结果值，不包含市值曲线、哈希或重定价算法。
 */
package org.sectorbourse.bootstrap.runtime;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;
import org.sectorbourse.contracts.market.Price;

/** NPC 股票 bootstrap 估值的单一 Rust 端口。 */
public interface NpcEquityBootstrapValuationPortV1 {
  /** 返回当前冻结政策的只读元数据。 */
  PolicyV1 policy();

  /**
   * 计算单个公司的模型市值、停产重定价与可选基本面参考价。
   *
   * @param projection 已分类经营公司投影
   * @param disruption 同一工具停产暴露；{@code null} 表示证据不可用
   * @param sharesOutstandingUnits 正 bootstrap 股本
   * @param candidateMarkAvailable 独立估值是否给出可用 mark
   * @return 经 Rust 计算的不可变结果
   */
  EvaluationV1 evaluate(
      EconomyCompanyProjectionV1 projection,
      IndustryDisruptionProjectionV1 disruption,
      long sharesOutstandingUnits,
      boolean candidateMarkAvailable);

  /** 当前版本的 bootstrap 市值政策元数据。 */
  final class PolicyV1 {
    private final String policyVersion;
    private final long minimumMarketCapCredits;
    private final long maximumMarketCapCredits;
    private final String policyHash;

    /** 创建经范围校验的政策元数据。 */
    public PolicyV1(
        String policyVersion,
        long minimumMarketCapCredits,
        long maximumMarketCapCredits,
        String policyHash) {
      if (Objects.requireNonNull(policyVersion, "policyVersion").trim().isEmpty()) {
        throw new IllegalArgumentException("policyVersion must not be blank");
      }
      if (!Objects.requireNonNull(policyHash, "policyHash").matches("[0-9a-f]{64}")) {
        throw new IllegalArgumentException("policyHash must be a lower-case SHA-256");
      }
      this.policyVersion = policyVersion;
      if (minimumMarketCapCredits <= 0L || maximumMarketCapCredits < minimumMarketCapCredits) {
        throw new IllegalArgumentException("market-cap range must be positive and ordered");
      }
      this.minimumMarketCapCredits = minimumMarketCapCredits;
      this.maximumMarketCapCredits = maximumMarketCapCredits;
      this.policyHash = policyHash;
    }

    /** 返回政策版本。 */
    public String policyVersion() {
      return policyVersion;
    }

    /** 返回模型市值闭区间下限。 */
    public long minimumMarketCapCredits() {
      return minimumMarketCapCredits;
    }

    /** 返回模型市值闭区间上限。 */
    public long maximumMarketCapCredits() {
      return maximumMarketCapCredits;
    }

    /** 返回规范政策哈希。 */
    public String policyHash() {
      return policyHash;
    }
  }

  /** 单个公司的 Rust bootstrap 估值结果。 */
  final class EvaluationV1 {
    private final String policyVersion;
    private final String policyHash;
    private final OptionalLong marketCapCredits;
    private final OptionalLong adjustedMarketCapCredits;
    private final Optional<String> repricingPolicyVersion;
    private final OptionalLong repricingDeductionCredits;
    private final boolean repricingApplied;
    private final boolean repricingFlooredAtMinimum;
    private final Optional<Price> fundamentalReferencePrice;

    /** 创建经闭合校验的评估结果。 */
    public EvaluationV1(
        String policyVersion,
        String policyHash,
        OptionalLong marketCapCredits,
        OptionalLong adjustedMarketCapCredits,
        Optional<String> repricingPolicyVersion,
        OptionalLong repricingDeductionCredits,
        boolean repricingApplied,
        boolean repricingFlooredAtMinimum,
        Optional<Price> fundamentalReferencePrice) {
      if (Objects.requireNonNull(policyVersion, "policyVersion").trim().isEmpty()) {
        throw new IllegalArgumentException("policyVersion must not be blank");
      }
      if (!Objects.requireNonNull(policyHash, "policyHash").matches("[0-9a-f]{64}")) {
        throw new IllegalArgumentException("policyHash must be a lower-case SHA-256");
      }
      this.policyVersion = policyVersion;
      this.policyHash = policyHash;
      this.marketCapCredits = Objects.requireNonNull(marketCapCredits, "marketCapCredits");
      this.adjustedMarketCapCredits =
          Objects.requireNonNull(adjustedMarketCapCredits, "adjustedMarketCapCredits");
      this.repricingPolicyVersion =
          Objects.requireNonNull(repricingPolicyVersion, "repricingPolicyVersion");
      this.repricingDeductionCredits =
          Objects.requireNonNull(repricingDeductionCredits, "repricingDeductionCredits");
      this.repricingApplied = repricingApplied;
      this.repricingFlooredAtMinimum = repricingFlooredAtMinimum;
      this.fundamentalReferencePrice =
          Objects.requireNonNull(fundamentalReferencePrice, "fundamentalReferencePrice");
      if (marketCapCredits.isPresent() != adjustedMarketCapCredits.isPresent()) {
        throw new IllegalArgumentException("market cap availability must remain paired");
      }
      if (marketCapCredits.isPresent()
          && (marketCapCredits.getAsLong() <= 0L
              || adjustedMarketCapCredits.getAsLong() <= 0L
              || adjustedMarketCapCredits.getAsLong() > marketCapCredits.getAsLong())) {
        throw new IllegalArgumentException("adjusted market cap must remain positive and bounded");
      }
      if (!repricingApplied && repricingDeductionCredits.isPresent()) {
        throw new IllegalArgumentException("unapplied repricing must not carry a deduction");
      }
      if (repricingApplied != repricingPolicyVersion.isPresent()) {
        throw new IllegalArgumentException("repricing policy version must match applied flag");
      }
      if (repricingApplied
          && (!repricingDeductionCredits.isPresent()
              || repricingDeductionCredits.getAsLong() <= 0L)) {
        throw new IllegalArgumentException("applied repricing requires a positive deduction");
      }
      if (fundamentalReferencePrice.isPresent() && !marketCapCredits.isPresent()) {
        throw new IllegalArgumentException("reference price requires a market cap");
      }
    }

    /** 返回政策版本。 */
    public String policyVersion() {
      return policyVersion;
    }

    /** 返回政策哈希。 */
    public String policyHash() {
      return policyHash;
    }

    /** 返回停产重定价前模型市值。 */
    public OptionalLong marketCapCredits() {
      return marketCapCredits;
    }

    /** 返回停产重定价后模型市值。 */
    public OptionalLong adjustedMarketCapCredits() {
      return adjustedMarketCapCredits;
    }

    /** 返回停产重定价政策版本；未应用时为空。 */
    public Optional<String> repricingPolicyVersion() {
      return repricingPolicyVersion;
    }

    /** 返回整信用点扣减。 */
    public OptionalLong repricingDeductionCredits() {
      return repricingDeductionCredits;
    }

    /** 返回是否应用停产扣减。 */
    public boolean repricingApplied() {
      return repricingApplied;
    }

    /** 返回扣减是否钳制为至少保留一信用点。 */
    public boolean repricingFlooredAtMinimum() {
      return repricingFlooredAtMinimum;
    }

    /** 返回可选基本面参考价。 */
    public Optional<Price> fundamentalReferencePrice() {
      return fundamentalReferencePrice;
    }
  }
}
