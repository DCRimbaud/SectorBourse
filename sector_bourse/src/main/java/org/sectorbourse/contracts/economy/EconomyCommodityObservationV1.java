/*
 * 职责：承载 Rust ABI155 已规范化、排序并计算 observationHash 的商品观察 DTO。
 * 边界：标识规范化、标签排序、可选项语义与哈希全部由 Rust 单源完成。
 */
package org.sectorbourse.contracts.economy;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractEconomyCommodityObservationV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsResultV1T;

/** 保留在行业旁的不可变商品证据。 */
public final class EconomyCommodityObservationV1 {
  private final String commodityId;
  private final String normalizedCommodityId;
  private final Optional<String> displayName;
  private final OptionalLong sourceQuantity;
  private final List<String> tags;
  private final List<String> categories;
  private final String observationHash;

  public EconomyCommodityObservationV1(
      String commodityId,
      Optional<String> displayName,
      OptionalLong sourceQuantity,
      Collection<String> tags,
      Collection<String> categories) {
    this(project(candidate(commodityId, displayName, sourceQuantity, tags, categories)));
  }

  private EconomyCommodityObservationV1(
      SxbCompanyEconomyEquityClosureContractEconomyCommodityObservationV1T source) {
    this.commodityId = Objects.requireNonNull(source.getCommodityId(), "commodityId");
    this.normalizedCommodityId =
        Objects.requireNonNull(source.getNormalizedCommodityId(), "normalizedCommodityId");
    this.displayName = Optional.ofNullable(source.getDisplayName());
    this.sourceQuantity =
        source.getHasSourceQuantity()
            ? OptionalLong.of(source.getSourceQuantity())
            : OptionalLong.empty();
    this.tags = stringList(source.getTags(), "tags");
    this.categories = stringList(source.getCategories(), "categories");
    this.observationHash = Objects.requireNonNull(source.getObservationHash(), "observationHash");
  }

  private EconomyCommodityObservationV1(
      String commodityId,
      String normalizedCommodityId,
      Optional<String> displayName,
      OptionalLong sourceQuantity,
      List<String> tags,
      List<String> categories,
      String observationHash) {
    this.commodityId = Objects.requireNonNull(commodityId, "commodityId");
    this.normalizedCommodityId =
        Objects.requireNonNull(normalizedCommodityId, "normalizedCommodityId");
    this.displayName = Objects.requireNonNull(displayName, "displayName");
    this.sourceQuantity = Objects.requireNonNull(sourceQuantity, "sourceQuantity");
    this.tags = Collections.unmodifiableList(new ArrayList<String>(tags));
    this.categories = Collections.unmodifiableList(new ArrayList<String>(categories));
    this.observationHash = Objects.requireNonNull(observationHash, "observationHash");
  }

  /** 原样映射 Rust 已校验字段与哈希。 */
  public static EconomyCommodityObservationV1 fromAuthoritativeFields(
      String commodityId,
      String normalizedCommodityId,
      Optional<String> displayName,
      OptionalLong sourceQuantity,
      List<String> tags,
      List<String> categories,
      String observationHash) {
    return new EconomyCommodityObservationV1(
        commodityId,
        normalizedCommodityId,
        displayName,
        sourceQuantity,
        tags,
        categories,
        observationHash);
  }

  static SxbCompanyEconomyEquityClosureContractEconomyCommodityObservationV1T encodeWire(
      EconomyCommodityObservationV1 value) {
    return candidate(
        value.commodityId, value.displayName, value.sourceQuantity, value.tags, value.categories);
  }

  static EconomyCommodityObservationV1 fromWire(
      SxbCompanyEconomyEquityClosureContractEconomyCommodityObservationV1T source) {
    return new EconomyCommodityObservationV1(source);
  }

  public String commodityId() {
    return commodityId;
  }

  public String normalizedCommodityId() {
    return normalizedCommodityId;
  }

  public Optional<String> displayName() {
    return displayName;
  }

  public OptionalLong sourceQuantity() {
    return sourceQuantity;
  }

  public List<String> tags() {
    return Collections.unmodifiableList(new ArrayList<String>(tags));
  }

  public List<String> categories() {
    return Collections.unmodifiableList(new ArrayList<String>(categories));
  }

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

  private static SxbCompanyEconomyEquityClosureContractEconomyCommodityObservationV1T candidate(
      String commodityId,
      Optional<String> displayName,
      OptionalLong sourceQuantity,
      Collection<String> tags,
      Collection<String> categories) {
    SxbCompanyEconomyEquityClosureContractEconomyCommodityObservationV1T target =
        new SxbCompanyEconomyEquityClosureContractEconomyCommodityObservationV1T();
    target.setCommodityId(Objects.requireNonNull(commodityId, "commodityId"));
    target.setDisplayName(Objects.requireNonNull(displayName, "displayName").orElse(null));
    Objects.requireNonNull(sourceQuantity, "sourceQuantity");
    target.setHasSourceQuantity(sourceQuantity.isPresent());
    target.setSourceQuantity(sourceQuantity.isPresent() ? sourceQuantity.getAsLong() : 0L);
    target.setTags(Objects.requireNonNull(tags, "tags").toArray(new String[0]));
    target.setCategories(Objects.requireNonNull(categories, "categories").toArray(new String[0]));
    return target;
  }

  private static SxbCompanyEconomyEquityClosureContractEconomyCommodityObservationV1T project(
      SxbCompanyEconomyEquityClosureContractEconomyCommodityObservationV1T candidate) {
    SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T request =
        org.sectorbourse.contracts.company.CompanyEconomyEquityContractProtocolV1.request(
            "ECONOMY_COMMODITY_OBSERVATION");
    request.setEconomyCommodityObservation(candidate);
    SxbOp155ProjectCompanyEconomyEquityContractsResultV1T result =
        org.sectorbourse.contracts.company.CompanyEconomyEquityContractProtocolV1.project(request);
    if (result.getCommodityObservation() == null) {
      throw new IllegalStateException("economy commodity observation projection is missing");
    }
    return result.getCommodityObservation();
  }

  private static List<String> stringList(String[] source, String label) {
    if (source == null) {
      throw new IllegalStateException(label + " is missing");
    }
    List<String> output = new ArrayList<String>(source.length);
    for (String value : source) {
      output.add(Objects.requireNonNull(value, label + " item"));
    }
    return Collections.unmodifiableList(output);
  }
}
