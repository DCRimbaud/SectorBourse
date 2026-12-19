// 股权估值候选：保存公允价值区间、方法、质量、理由和证据哈希。
// 区间上下界、货币金额和来源证据必须闭包；不可用候选保留原因而不是伪造价格。
package org.sectorbourse.contracts.valuation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RatePpm;

/**
 * 不可变的可审计估值结果与报价前候选。
 *
 * <p>该候选不包含任何买入价、卖出价、订单、成交、账户或账本权限。下游 行情模块可以消费 {@code QUOTE_CANDIDATE}，但仍必须应用流动性、点差、 价格冲击和执行规则。
 */
public final class EquityValuationCandidateV1 {
  private static final Comparator<ValuationComponentV1> COMPONENT_ORDER =
      Comparator.comparing(ValuationComponentV1::kind);

  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String companyId;
  private final long generation;
  private final String instrumentId;
  private final String inputHash;
  private final String projectionHash;
  private final String lifecycleStateHash;
  private final String policyHash;
  private final ValuationCandidateStatusV1 status;
  private final ValuationQualityV1 quality;
  private final RatePpm confidence;
  private final Optional<FairValueRangeV1> fairValueRange;
  private final Optional<Price> markPrice;
  private final List<ValuationComponentV1> components;
  private final List<ValuationReasonCodeV1> reasonCodes;
  private final String candidateHash;

  /**
   * 由输入、策略和派生计算证据创建一个完整候选。
   *
   * @param input 精确的估值输入
   * @param policy 精确应用的策略
   * @param status 就绪状态
   * @param quality 数据质量分类
   * @param confidence 单位区间置信度
   * @param fairValueRange 可选的聚合公允价值区间
   * @param markPrice 可选的标记价格，只要存在区间则必填
   * @param components 包含的估值组件
   * @param reasonCodes 完整的机器可读解释
   */
  public EquityValuationCandidateV1(
      EquityValuationInputV1 input,
      EquityValuationPolicyV1 policy,
      ValuationCandidateStatusV1 status,
      ValuationQualityV1 quality,
      RatePpm confidence,
      Optional<FairValueRangeV1> fairValueRange,
      Optional<Price> markPrice,
      List<ValuationComponentV1> components,
      List<ValuationReasonCodeV1> reasonCodes) {
    Objects.requireNonNull(input, "input");
    Objects.requireNonNull(policy, "policy");
    this.schemaVersion = EquityValuationPolicyV1.SCHEMA_VERSION;
    this.canonicalEncodingVersion = EquityValuationPolicyV1.CANONICAL_ENCODING_VERSION;
    this.companyId = input.projection().company().companyId();
    this.generation = input.projection().company().generation();
    this.instrumentId = input.projection().instrument().instrumentSpec().instrumentId();
    this.inputHash = input.inputHash();
    this.projectionHash = input.projection().projectionHash();
    this.lifecycleStateHash = input.lifecycle().stateHash();
    this.policyHash = policy.policyHash();
    this.status = Objects.requireNonNull(status, "status");
    this.quality = Objects.requireNonNull(quality, "quality");
    this.confidence = Objects.requireNonNull(confidence, "confidence");
    this.fairValueRange = Objects.requireNonNull(fairValueRange, "fairValueRange");
    this.markPrice = Objects.requireNonNull(markPrice, "markPrice");
    this.components = sortedComponents(components);
    this.reasonCodes = sortedReasons(reasonCodes);
    validateState();
    this.candidateHash = ValuationCanonicalHash.candidate(this);
  }

  /**
   * 返回估值模式版本。
   *
   * @return 正的模式版本
   */
  public int schemaVersion() {
    return schemaVersion;
  }

  /**
   * 返回规范编码版本。
   *
   * @return 正的规范编码版本
   */
  public int canonicalEncodingVersion() {
    return canonicalEncodingVersion;
  }

  /**
   * 返回稳定的公司标识。
   *
   * @return 规范的公司 ID
   */
  public String companyId() {
    return companyId;
  }

  /**
   * 返回公司代次。
   *
   * @return 非负的代次
   */
  public long generation() {
    return generation;
  }

  /**
   * 返回关联的权益工具标识。
   *
   * @return 稳定的工具 ID
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回精确的输入哈希。
   *
   * @return 小写 SHA-256 输入哈希
   */
  public String inputHash() {
    return inputHash;
  }

  /**
   * 返回源公司投影哈希。
   *
   * @return 小写 SHA-256 投影哈希
   */
  public String projectionHash() {
    return projectionHash;
  }

  /**
   * 返回已提交的生命周期状态哈希。
   *
   * @return 小写 SHA-256 生命周期哈希
   */
  public String lifecycleStateHash() {
    return lifecycleStateHash;
  }

  /**
   * 返回精确的策略哈希。
   *
   * @return 小写 SHA-256 策略哈希
   */
  public String policyHash() {
    return policyHash;
  }

  /**
   * 返回候选的就绪状态。
   *
   * @return 估值候选状态
   */
  public ValuationCandidateStatusV1 status() {
    return status;
  }

  /**
   * 返回数据质量分类。
   *
   * @return 估值质量
   */
  public ValuationQualityV1 quality() {
    return quality;
  }

  /**
   * 返回单位区间的估值置信度。
   *
   * @return 以百万分之几表示的置信度
   */
  public RatePpm confidence() {
    return confidence;
  }

  /**
   * 返回可选的聚合公允价值区间。
   *
   * @return 可选的正区间
   */
  public Optional<FairValueRangeV1> fairValueRange() {
    return fairValueRange;
  }

  /**
   * 返回可选的标记价格。
   *
   * @return 可选的正标记价格
   */
  public Optional<Price> markPrice() {
    return markPrice;
  }

  /**
   * 按方法顺序返回包含的组件证据。
   *
   * @return 不可变的组件列表
   */
  public List<ValuationComponentV1> components() {
    return Collections.unmodifiableList(new ArrayList<ValuationComponentV1>(components));
  }

  /**
   * 按声明顺序返回完整原因。
   *
   * @return 不可变的原因列表
   */
  public List<ValuationReasonCodeV1> reasonCodes() {
    return Collections.unmodifiableList(new ArrayList<ValuationReasonCodeV1>(reasonCodes));
  }

  /**
   * 返回正常的下游报价构建是否可以消费该候选。
   *
   * @return 仅当为报价候选时为 {@code true}
   */
  public boolean quoteEligible() {
    return status == ValuationCandidateStatusV1.QUOTE_CANDIDATE;
  }

  /**
   * 返回规范的完整候选哈希。
   *
   * @return 小写 SHA-256 候选哈希
   */
  public String candidateHash() {
    return candidateHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof EquityValuationCandidateV1)) {
      return false;
    }
    return candidateHash.equals(((EquityValuationCandidateV1) other).candidateHash);
  }

  @Override
  public int hashCode() {
    return candidateHash.hashCode();
  }

  private void validateState() {
    if (status == ValuationCandidateStatusV1.INSUFFICIENT_DATA) {
      if (fairValueRange.isPresent() || markPrice.isPresent() || !components.isEmpty()) {
        throw new IllegalArgumentException(
            "insufficient-data candidate cannot contain value components");
      }
      if (quality != ValuationQualityV1.INSUFFICIENT) {
        throw new IllegalArgumentException(
            "insufficient-data candidate must have insufficient quality");
      }
    } else {
      if (!fairValueRange.isPresent() || !markPrice.isPresent() || components.isEmpty()) {
        throw new IllegalArgumentException("ready candidate requires range, mark, and components");
      }
      if (!fairValueRange.get().contains(markPrice.get())) {
        throw new IllegalArgumentException("mark price must lie inside the fair-value range");
      }
      if (quality == ValuationQualityV1.INSUFFICIENT) {
        throw new IllegalArgumentException("ready candidate cannot have insufficient quality");
      }
      long normalizedWeight = 0L;
      for (ValuationComponentV1 component : components) {
        normalizedWeight += component.normalizedWeight().ppm();
      }
      if (normalizedWeight != RatePpm.RATIO_DENOMINATOR) {
        throw new IllegalArgumentException("candidate component weights must sum to one");
      }
    }
  }

  private static List<ValuationComponentV1> sortedComponents(List<ValuationComponentV1> values) {
    Objects.requireNonNull(values, "components");
    List<ValuationComponentV1> copied = new ArrayList<ValuationComponentV1>(values.size());
    EnumSet<ValuationMethodKindV1> kinds = EnumSet.noneOf(ValuationMethodKindV1.class);
    for (ValuationComponentV1 value : values) {
      ValuationComponentV1 checked = Objects.requireNonNull(value, "component");
      if (!kinds.add(checked.kind())) {
        throw new IllegalArgumentException("candidate contains duplicate valuation method");
      }
      copied.add(checked);
    }
    Collections.sort(copied, COMPONENT_ORDER);
    return Collections.unmodifiableList(copied);
  }

  private static List<ValuationReasonCodeV1> sortedReasons(List<ValuationReasonCodeV1> values) {
    Objects.requireNonNull(values, "reasonCodes");
    EnumSet<ValuationReasonCodeV1> unique = EnumSet.noneOf(ValuationReasonCodeV1.class);
    for (ValuationReasonCodeV1 value : values) {
      unique.add(Objects.requireNonNull(value, "reasonCode"));
    }
    return Collections.unmodifiableList(new ArrayList<ValuationReasonCodeV1>(unique));
  }
}
