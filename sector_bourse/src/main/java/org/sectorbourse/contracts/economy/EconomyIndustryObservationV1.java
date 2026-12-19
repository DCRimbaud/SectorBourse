// 承载同一市场单个被观测行业的不可变原始证据，保留源标识符与规范化标识符双份字段。
// 可选数量缺失时必须保持缺失语义，禁止静默转换为零；构造时对全部必需字段做校验。
// 商品列表按商品标识、源数量与观测哈希做确定性排序，保证跨进程遍历顺序稳定。
// 观测哈希在构造时计算，仅绑定与区域设置无关的业务字段，显示名称不参与哈希。
// 本类为纯值对象，无持久化与线程同步需求，天然线程安全。

package org.sectorbourse.contracts.economy;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;

/** 针对同一市场上一个被观测行业的不可变原始证据。 */
public final class EconomyIndustryObservationV1 {
  private static final Comparator<EconomyCommodityObservationV1> COMMODITY_ORDER =
      new Comparator<EconomyCommodityObservationV1>() {
        @Override
        public int compare(
            EconomyCommodityObservationV1 left, EconomyCommodityObservationV1 right) {
          int comparison = left.commodityId().compareTo(right.commodityId());
          if (comparison != 0) {
            return comparison;
          }
          comparison = compareOptionalLong(left.sourceQuantity(), right.sourceQuantity());
          if (comparison != 0) {
            return comparison;
          }
          return left.observationHash().compareTo(right.observationHash());
        }
      };

  private final String marketId;
  private final String factionId;
  private final String normalizedFactionId;
  private final String industryId;
  private final String normalizedIndustryId;
  private final Optional<String> industryName;
  private final OptionalLong sourceQuantity;
  private final EconomyIndustryKindV1 kind;
  private final EconomyIndustryOperationalEvidenceV1 operationalEvidence;
  private final OptionalLong incomeMinorUnits;
  private final OptionalLong upkeepMinorUnits;
  private final OptionalLong disruptedDaysMilli;
  private final OptionalLong permanentDamageMinorUnits;
  private final OptionalLong restartCostMinorUnits;
  private final List<String> tags;
  private final List<String> categories;
  private final List<EconomyCommodityObservationV1> commodities;
  private final String observationHash;

  /**
   * 创建一个不可变的行业观测，不丢弃源证据。
   *
   * @param marketId 稳定的源市场标识符
   * @param factionId 稳定的所有者派系标识符
   * @param industryId 稳定的源行业标识符
   * @param industryName 可选的源显示名称
   * @param sourceQuantity 可选的源数量；缺失永远不会被转换为零
   * @param tags 仅用于语义匹配的公开源标签
   * @param categories 仅用于语义匹配的公开源类别
   * @param commodities 与该行业关联的被观测商品
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果标识符或可选显示名称无效
   */
  public EconomyIndustryObservationV1(
      String marketId,
      String factionId,
      String industryId,
      Optional<String> industryName,
      OptionalLong sourceQuantity,
      Collection<String> tags,
      Collection<String> categories,
      Collection<EconomyCommodityObservationV1> commodities) {
    this(
        marketId,
        factionId,
        industryId,
        industryName,
        sourceQuantity,
        EconomyIndustryKindV1.INDUSTRY,
        EconomyIndustryOperationalEvidenceV1.npcOperating(),
        OptionalLong.empty(),
        OptionalLong.empty(),
        OptionalLong.empty(),
        tags,
        categories,
        commodities);
  }

  /**
   * 创建一个带有显式源类型和财务证据的不可变行业观测。
   *
   * @param marketId 稳定的源市场标识符
   * @param factionId 稳定的所有者派系标识符
   * @param industryId 稳定的源行业标识符
   * @param industryName 可选的源显示名称
   * @param sourceQuantity 可选的源数量；缺失永远不会被转换为零
   * @param kind 稳定的源类型
   * @param incomeMinorUnits 可选的月收入，单位为万分之一信用点
   * @param upkeepMinorUnits 可选的月维护费，单位为万分之一信用点
   * @param disruptedDaysMilli 可选的剩余中断时间，单位为千分之一天
   * @param tags 仅用于语义匹配的公开源标签
   * @param categories 仅用于语义匹配的公开源类别
   * @param commodities 与该行业关联的被观测商品
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果标识符或可选显示名称无效
   */
  public EconomyIndustryObservationV1(
      String marketId,
      String factionId,
      String industryId,
      Optional<String> industryName,
      OptionalLong sourceQuantity,
      EconomyIndustryKindV1 kind,
      OptionalLong incomeMinorUnits,
      OptionalLong upkeepMinorUnits,
      OptionalLong disruptedDaysMilli,
      Collection<String> tags,
      Collection<String> categories,
      Collection<EconomyCommodityObservationV1> commodities) {
    this(
        marketId,
        factionId,
        industryId,
        industryName,
        sourceQuantity,
        kind,
        EconomyIndustryOperationalEvidenceV1.npcOperating(),
        incomeMinorUnits,
        upkeepMinorUnits,
        disruptedDaysMilli,
        tags,
        categories,
        commodities);
  }

  /**
   * 创建一个带有显式生命周期和财务证据的不可变行业观测。
   *
   * @param marketId 稳定的源市场标识符
   * @param factionId 稳定的所有者派系标识符
   * @param industryId 稳定的源行业标识符
   * @param industryName 可选的源显示名称
   * @param sourceQuantity 可选的源数量；缺失永远不会被转换为零
   * @param kind 稳定的源类型
   * @param operationalEvidence 源所有权和生命周期证据
   * @param incomeMinorUnits 可选的月收入，单位为万分之一信用点
   * @param upkeepMinorUnits 可选的月维护费，单位为万分之一信用点
   * @param disruptedDaysMilli 可选的剩余中断时间，单位为千分之一天
   * @param tags 仅用于语义匹配的公开源标签
   * @param categories 仅用于语义匹配的公开源类别
   * @param commodities 与该行业关联的被观测商品
   */
  public EconomyIndustryObservationV1(
      String marketId,
      String factionId,
      String industryId,
      Optional<String> industryName,
      OptionalLong sourceQuantity,
      EconomyIndustryKindV1 kind,
      EconomyIndustryOperationalEvidenceV1 operationalEvidence,
      OptionalLong incomeMinorUnits,
      OptionalLong upkeepMinorUnits,
      OptionalLong disruptedDaysMilli,
      Collection<String> tags,
      Collection<String> categories,
      Collection<EconomyCommodityObservationV1> commodities) {
    this(
        marketId,
        factionId,
        industryId,
        industryName,
        sourceQuantity,
        kind,
        operationalEvidence,
        incomeMinorUnits,
        upkeepMinorUnits,
        disruptedDaysMilli,
        tags,
        categories,
        commodities,
        OptionalLong.empty(),
        OptionalLong.empty());
  }

  /**
   * 创建带显式永久损伤与重启成本证据的不可变行业观测。
   *
   * <p>两项成本只能由结构化来源提供；缺失保持 empty，不从破坏布尔、剩余天数或 Tooltip 文本反推。
   */
  public EconomyIndustryObservationV1(
      String marketId,
      String factionId,
      String industryId,
      Optional<String> industryName,
      OptionalLong sourceQuantity,
      EconomyIndustryKindV1 kind,
      EconomyIndustryOperationalEvidenceV1 operationalEvidence,
      OptionalLong incomeMinorUnits,
      OptionalLong upkeepMinorUnits,
      OptionalLong disruptedDaysMilli,
      Collection<String> tags,
      Collection<String> categories,
      Collection<EconomyCommodityObservationV1> commodities,
      OptionalLong permanentDamageMinorUnits,
      OptionalLong restartCostMinorUnits) {
    this.marketId = EconomyContractText.requireIdentifier(marketId, "marketId");
    this.factionId = EconomyContractText.requireIdentifier(factionId, "factionId");
    this.normalizedFactionId = EconomyContractText.normalizeToken(factionId, "factionId");
    this.industryId = EconomyContractText.requireIdentifier(industryId, "industryId");
    this.normalizedIndustryId = EconomyContractText.normalizeToken(industryId, "industryId");
    this.industryName =
        EconomyContractText.requireOptionalDisplayName(industryName, "industryName");
    this.sourceQuantity =
        EconomyContractText.requireOptionalQuantity(sourceQuantity, "sourceQuantity");
    this.kind = Objects.requireNonNull(kind, "kind");
    this.operationalEvidence = Objects.requireNonNull(operationalEvidence, "operationalEvidence");
    this.incomeMinorUnits =
        EconomyContractText.requireOptionalQuantity(incomeMinorUnits, "incomeMinorUnits");
    this.upkeepMinorUnits =
        EconomyContractText.requireOptionalQuantity(upkeepMinorUnits, "upkeepMinorUnits");
    this.disruptedDaysMilli =
        EconomyContractText.requireOptionalQuantity(disruptedDaysMilli, "disruptedDaysMilli");
    this.permanentDamageMinorUnits =
        requireNonNegativeOptional(permanentDamageMinorUnits, "permanentDamageMinorUnits");
    this.restartCostMinorUnits =
        requireNonNegativeOptional(restartCostMinorUnits, "restartCostMinorUnits");
    this.tags = EconomyContractText.normalizedTokens(tags, "industryTags");
    this.categories = EconomyContractText.normalizedTokens(categories, "industryCategories");
    Objects.requireNonNull(commodities, "commodities");
    List<EconomyCommodityObservationV1> copied =
        new ArrayList<EconomyCommodityObservationV1>(commodities.size());
    for (EconomyCommodityObservationV1 commodity : commodities) {
      copied.add(Objects.requireNonNull(commodity, "commodity"));
    }
    Collections.sort(copied, COMMODITY_ORDER);
    this.commodities = Collections.unmodifiableList(copied);
    this.observationHash = EconomyCanonicalHash.industryObservation(this);
  }

  /**
   * 返回稳定的源市场标识符。
   *
   * @return 去除首尾空格的市场标识符
   */
  public String marketId() {
    return marketId;
  }

  /**
   * 返回原始的稳定派系标识符。
   *
   * @return 去除首尾空格的派系标识符
   */
  public String factionId() {
    return factionId;
  }

  /**
   * 返回用于聚合的与区域设置无关的派系标识符。
   *
   * @return 规范化的派系标识符
   */
  public String normalizedFactionId() {
    return normalizedFactionId;
  }

  /**
   * 返回原始的稳定行业标识符。
   *
   * @return 去除首尾空格的行业标识符
   */
  public String industryId() {
    return industryId;
  }

  /**
   * 返回用于规则匹配的与区域设置无关的行业标识符。
   *
   * @return 规范化的行业标识符
   */
  public String normalizedIndustryId() {
    return normalizedIndustryId;
  }

  /**
   * 返回可选的源显示名称。
   *
   * @return 可选的行业显示名称
   */
  public Optional<String> industryName() {
    return industryName;
  }

  /**
   * 返回可选的源数量。
   *
   * @return 可选的源数量，保留缺失状态
   */
  public OptionalLong sourceQuantity() {
    return sourceQuantity;
  }

  /**
   * 返回稳定的源类型。
   *
   * @return 源类型
   */
  public EconomyIndustryKindV1 kind() {
    return kind;
  }

  /**
   * 返回源所有权和生命周期证据。
   *
   * @return 运营证据
   */
  public EconomyIndustryOperationalEvidenceV1 operationalEvidence() {
    return operationalEvidence;
  }

  /**
   * 返回被观测的月收入，单位为万分之一信用点。
   *
   * @return 可选的月收入
   */
  public OptionalLong incomeMinorUnits() {
    return incomeMinorUnits;
  }

  /**
   * 返回被观测的月维护费，单位为万分之一信用点。
   *
   * @return 可选的月维护费
   */
  public OptionalLong upkeepMinorUnits() {
    return upkeepMinorUnits;
  }

  /**
   * 返回被观测的剩余中断时间，单位为千分之一天。
   *
   * @return 可选的剩余中断时间
   */
  public OptionalLong disruptedDaysMilli() {
    return disruptedDaysMilli;
  }

  public OptionalLong permanentDamageMinorUnits() {
    return permanentDamageMinorUnits;
  }

  public OptionalLong restartCostMinorUnits() {
    return restartCostMinorUnits;
  }

  /**
   * 按稳定顺序返回规范化标签。
   *
   * @return 不可变的规范化标签
   */
  public List<String> tags() {
    return Collections.unmodifiableList(new ArrayList<String>(tags));
  }

  /**
   * 按稳定顺序返回规范化类别。
   *
   * @return 不可变的规范化类别
   */
  public List<String> categories() {
    return Collections.unmodifiableList(new ArrayList<String>(categories));
  }

  /**
   * 按确定性的原始证据顺序返回商品。
   *
   * @return 不可变的已排序商品
   */
  public List<EconomyCommodityObservationV1> commodities() {
    return commodities;
  }

  /**
   * 返回绑定与区域设置无关的行业业务字段的规范哈希。
   *
   * <p>可选的显示名称仅保留用于展示，但不包含在此哈希中。
   *
   * @return 小写的 SHA-256 观测哈希
   */
  public String observationHash() {
    return observationHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof EconomyIndustryObservationV1)) {
      return false;
    }
    EconomyIndustryObservationV1 that = (EconomyIndustryObservationV1) other;
    return marketId.equals(that.marketId)
        && factionId.equals(that.factionId)
        && industryId.equals(that.industryId)
        && industryName.equals(that.industryName)
        && sourceQuantity.equals(that.sourceQuantity)
        && kind == that.kind
        && operationalEvidence.equals(that.operationalEvidence)
        && incomeMinorUnits.equals(that.incomeMinorUnits)
        && upkeepMinorUnits.equals(that.upkeepMinorUnits)
        && disruptedDaysMilli.equals(that.disruptedDaysMilli)
        && permanentDamageMinorUnits.equals(that.permanentDamageMinorUnits)
        && restartCostMinorUnits.equals(that.restartCostMinorUnits)
        && tags.equals(that.tags)
        && categories.equals(that.categories)
        && commodities.equals(that.commodities);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        marketId,
        factionId,
        industryId,
        industryName,
        sourceQuantity,
        kind,
        operationalEvidence,
        incomeMinorUnits,
        upkeepMinorUnits,
        disruptedDaysMilli,
        permanentDamageMinorUnits,
        restartCostMinorUnits,
        tags,
        categories,
        commodities);
  }

  private static int compareOptionalLong(OptionalLong left, OptionalLong right) {
    if (!left.isPresent()) {
      return right.isPresent() ? -1 : 0;
    }
    if (!right.isPresent()) {
      return 1;
    }
    return Long.compare(left.getAsLong(), right.getAsLong());
  }

  private static OptionalLong requireNonNegativeOptional(OptionalLong value, String field) {
    OptionalLong checked = EconomyContractText.requireOptionalQuantity(value, field);
    if (checked.isPresent() && checked.getAsLong() < 0L) {
      throw new IllegalArgumentException(field + " must be non-negative");
    }
    return checked;
  }
}
