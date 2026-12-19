// 不可变商品观测记录：构造时完成标识符校验、小写规范化、标签与类别的去重排序。
// sourceQuantity 的缺失状态被原样保留，绝不静默转换为零；显示名称仅用于展示，不参与 observationHash。
// observationHash 在构造时一次性计算并缓存，equals/hashCode 与哈希字段解耦，仅比较原始业务字段。

package org.sectorbourse.contracts.economy;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;

/** 保留在单个已观测行业旁的不可变原始商品证据。 */
public final class EconomyCommodityObservationV1 {
  private final String commodityId;
  private final String normalizedCommodityId;
  private final Optional<String> displayName;
  private final OptionalLong sourceQuantity;
  private final List<String> tags;
  private final List<String> categories;
  private final String observationHash;

  /**
   * 创建一条不可变的商品观测记录。
   *
   * @param commodityId 由数据源报告的稳定商品标识符
   * @param displayName 可选的数据源显示名称
   * @param sourceQuantity 可选的数据源数量；缺失永远不会被转换为零
   * @param tags 仅用于语义匹配的公开数据源标签
   * @param categories 仅用于语义匹配的公开数据源类别
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果标识符或可选显示名称无效
   */
  public EconomyCommodityObservationV1(
      String commodityId,
      Optional<String> displayName,
      OptionalLong sourceQuantity,
      Collection<String> tags,
      Collection<String> categories) {
    this.commodityId = EconomyContractText.requireIdentifier(commodityId, "commodityId");
    this.normalizedCommodityId = EconomyContractText.normalizeToken(commodityId, "commodityId");
    this.displayName =
        EconomyContractText.requireOptionalDisplayName(displayName, "commodityDisplayName");
    this.sourceQuantity =
        EconomyContractText.requireOptionalQuantity(sourceQuantity, "sourceQuantity");
    this.tags = EconomyContractText.normalizedTokens(tags, "commodityTags");
    this.categories = EconomyContractText.normalizedTokens(categories, "commodityCategories");
    this.observationHash = EconomyCanonicalHash.commodityObservation(this);
  }

  /**
   * 返回原始的稳定商品标识符。
   *
   * @return 去除首尾空白后的稳定商品标识符
   */
  public String commodityId() {
    return commodityId;
  }

  /**
   * 返回用于规则匹配的与区域设置无关的商品标识符。
   *
   * @return 规范化后的商品标识符
   */
  public String normalizedCommodityId() {
    return normalizedCommodityId;
  }

  /**
   * 返回可选的数据源显示名称。
   *
   * @return 可选的数据源显示名称
   */
  public Optional<String> displayName() {
    return displayName;
  }

  /**
   * 返回可选的数据源数量。
   *
   * @return 可选的数据源数量，缺失状态被保留
   */
  public OptionalLong sourceQuantity() {
    return sourceQuantity;
  }

  /**
   * 以稳定顺序返回规范化后的标签。
   *
   * @return 不可变的规范化标签
   */
  public List<String> tags() {
    return Collections.unmodifiableList(new ArrayList<String>(tags));
  }

  /**
   * 以稳定顺序返回规范化后的类别。
   *
   * @return 不可变的规范化类别
   */
  public List<String> categories() {
    return Collections.unmodifiableList(new ArrayList<String>(categories));
  }

  /**
   * 返回绑定与区域设置无关的商品业务字段的规范哈希。
   *
   * <p>可选的显示名称仅为展示而保留，但不包含在此哈希中。
   *
   * @return 小写 SHA-256 观测哈希
   */
  public String observationHash() {
    return observationHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof EconomyCommodityObservationV1)) {
      return false;
    }
    EconomyCommodityObservationV1 that = (EconomyCommodityObservationV1) other;
    return commodityId.equals(that.commodityId)
        && displayName.equals(that.displayName)
        && sourceQuantity.equals(that.sourceQuantity)
        && tags.equals(that.tags)
        && categories.equals(that.categories);
  }

  @Override
  public int hashCode() {
    return Objects.hash(commodityId, displayName, sourceQuantity, tags, categories);
  }
}
