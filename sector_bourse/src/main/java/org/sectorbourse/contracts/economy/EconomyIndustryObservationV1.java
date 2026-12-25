/*
 * 职责：承载 Rust ABI155 已规范化、排序并计算 observationHash 的行业观察 DTO。
 * 边界：字段校验、标签/商品排序去重、缺失语义与哈希由 Rust 单源完成。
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
import sxb.protocol.SxbCompanyEconomyEquityClosureContractEconomyIndustryObservationV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractEconomyOperationalEvidenceV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsResultV1T;

/** 针对同一市场上一个被观测行业的不可变原始证据。 */
public final class EconomyIndustryObservationV1 {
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
        commodities,
        OptionalLong.empty(),
        OptionalLong.empty());
  }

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
        commodities,
        OptionalLong.empty(),
        OptionalLong.empty());
  }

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
    this(
        project(
            candidate(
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
                commodities)));
  }

  private EconomyIndustryObservationV1(
      SxbCompanyEconomyEquityClosureContractEconomyIndustryObservationV1T source) {
    this.marketId = Objects.requireNonNull(source.getMarketId(), "marketId");
    this.factionId = Objects.requireNonNull(source.getFactionId(), "factionId");
    this.normalizedFactionId =
        Objects.requireNonNull(source.getNormalizedFactionId(), "normalizedFactionId");
    this.industryId = Objects.requireNonNull(source.getIndustryId(), "industryId");
    this.normalizedIndustryId =
        Objects.requireNonNull(source.getNormalizedIndustryId(), "normalizedIndustryId");
    this.industryName = Optional.ofNullable(source.getIndustryName());
    this.sourceQuantity =
        source.getHasSourceQuantity()
            ? OptionalLong.of(source.getSourceQuantity())
            : OptionalLong.empty();
    this.kind = EconomyIndustryKindV1.valueOf(source.getKind());
    SxbCompanyEconomyEquityClosureContractEconomyOperationalEvidenceV1T evidence =
        Objects.requireNonNull(source.getOperationalEvidence(), "operationalEvidence");
    this.operationalEvidence =
        new EconomyIndustryOperationalEvidenceV1(
            evidence.getPlayerOwned(),
            evidence.getFunctional(),
            evidence.getDisrupted(),
            evidence.getBuilding(),
            evidence.getUpgrading());
    this.incomeMinorUnits =
        optionalLong(source.getHasIncomeMinorUnits(), source.getIncomeMinorUnits());
    this.upkeepMinorUnits =
        optionalLong(source.getHasUpkeepMinorUnits(), source.getUpkeepMinorUnits());
    this.disruptedDaysMilli =
        optionalLong(source.getHasDisruptedDaysMilli(), source.getDisruptedDaysMilli());
    this.permanentDamageMinorUnits =
        optionalLong(
            source.getHasPermanentDamageMinorUnits(), source.getPermanentDamageMinorUnits());
    this.restartCostMinorUnits =
        optionalLong(source.getHasRestartCostMinorUnits(), source.getRestartCostMinorUnits());
    this.tags = immutableStrings(source.getTags(), "tags");
    this.categories = immutableStrings(source.getCategories(), "categories");
    SxbCompanyEconomyEquityClosureContractEconomyCommodityObservationV1T[] encodedCommodities =
        source.getCommodities();
    if (encodedCommodities == null) {
      throw new IllegalStateException("commodities is missing");
    }
    List<EconomyCommodityObservationV1> copied =
        new ArrayList<EconomyCommodityObservationV1>(encodedCommodities.length);
    for (SxbCompanyEconomyEquityClosureContractEconomyCommodityObservationV1T commodity :
        encodedCommodities) {
      copied.add(
          EconomyCommodityObservationV1.fromWire(Objects.requireNonNull(commodity, "commodity")));
    }
    this.commodities = Collections.unmodifiableList(copied);
    this.observationHash = Objects.requireNonNull(source.getObservationHash(), "observationHash");
  }

  private EconomyIndustryObservationV1(
      String marketId,
      String factionId,
      String normalizedFactionId,
      String industryId,
      String normalizedIndustryId,
      Optional<String> industryName,
      OptionalLong sourceQuantity,
      EconomyIndustryKindV1 kind,
      EconomyIndustryOperationalEvidenceV1 operationalEvidence,
      OptionalLong incomeMinorUnits,
      OptionalLong upkeepMinorUnits,
      OptionalLong disruptedDaysMilli,
      OptionalLong permanentDamageMinorUnits,
      OptionalLong restartCostMinorUnits,
      List<String> tags,
      List<String> categories,
      List<EconomyCommodityObservationV1> commodities,
      String observationHash) {
    this.marketId = marketId;
    this.factionId = factionId;
    this.normalizedFactionId = normalizedFactionId;
    this.industryId = industryId;
    this.normalizedIndustryId = normalizedIndustryId;
    this.industryName = industryName;
    this.sourceQuantity = sourceQuantity;
    this.kind = kind;
    this.operationalEvidence = operationalEvidence;
    this.incomeMinorUnits = incomeMinorUnits;
    this.upkeepMinorUnits = upkeepMinorUnits;
    this.disruptedDaysMilli = disruptedDaysMilli;
    this.permanentDamageMinorUnits = permanentDamageMinorUnits;
    this.restartCostMinorUnits = restartCostMinorUnits;
    this.tags = tags;
    this.categories = categories;
    this.commodities = commodities;
    this.observationHash = observationHash;
  }

  /** 原样映射 Rust 已校验字段、排序与哈希。 */
  public static EconomyIndustryObservationV1 fromAuthoritativeFields(
      String marketId,
      String factionId,
      String normalizedFactionId,
      String industryId,
      String normalizedIndustryId,
      Optional<String> industryName,
      OptionalLong sourceQuantity,
      EconomyIndustryKindV1 kind,
      EconomyIndustryOperationalEvidenceV1 operationalEvidence,
      OptionalLong incomeMinorUnits,
      OptionalLong upkeepMinorUnits,
      OptionalLong disruptedDaysMilli,
      OptionalLong permanentDamageMinorUnits,
      OptionalLong restartCostMinorUnits,
      List<String> tags,
      List<String> categories,
      List<EconomyCommodityObservationV1> commodities,
      String observationHash) {
    return new EconomyIndustryObservationV1(
        marketId,
        factionId,
        normalizedFactionId,
        industryId,
        normalizedIndustryId,
        industryName,
        sourceQuantity,
        kind,
        operationalEvidence,
        incomeMinorUnits,
        upkeepMinorUnits,
        disruptedDaysMilli,
        permanentDamageMinorUnits,
        restartCostMinorUnits,
        Collections.unmodifiableList(new ArrayList<String>(tags)),
        Collections.unmodifiableList(new ArrayList<String>(categories)),
        Collections.unmodifiableList(new ArrayList<EconomyCommodityObservationV1>(commodities)),
        observationHash);
  }

  static SxbCompanyEconomyEquityClosureContractEconomyIndustryObservationV1T encodeWire(
      EconomyIndustryObservationV1 value) {
    return candidate(
        value.marketId,
        value.factionId,
        value.industryId,
        value.industryName,
        value.sourceQuantity,
        value.kind,
        value.operationalEvidence,
        value.incomeMinorUnits,
        value.upkeepMinorUnits,
        value.disruptedDaysMilli,
        value.permanentDamageMinorUnits,
        value.restartCostMinorUnits,
        value.tags,
        value.categories,
        value.commodities);
  }

  static EconomyIndustryObservationV1 fromWire(
      SxbCompanyEconomyEquityClosureContractEconomyIndustryObservationV1T source) {
    return new EconomyIndustryObservationV1(source);
  }

  public String marketId() {
    return marketId;
  }

  public String factionId() {
    return factionId;
  }

  public String normalizedFactionId() {
    return normalizedFactionId;
  }

  public String industryId() {
    return industryId;
  }

  public String normalizedIndustryId() {
    return normalizedIndustryId;
  }

  public Optional<String> industryName() {
    return industryName;
  }

  public OptionalLong sourceQuantity() {
    return sourceQuantity;
  }

  public EconomyIndustryKindV1 kind() {
    return kind;
  }

  public EconomyIndustryOperationalEvidenceV1 operationalEvidence() {
    return operationalEvidence;
  }

  public OptionalLong incomeMinorUnits() {
    return incomeMinorUnits;
  }

  public OptionalLong upkeepMinorUnits() {
    return upkeepMinorUnits;
  }

  public OptionalLong disruptedDaysMilli() {
    return disruptedDaysMilli;
  }

  public OptionalLong permanentDamageMinorUnits() {
    return permanentDamageMinorUnits;
  }

  public OptionalLong restartCostMinorUnits() {
    return restartCostMinorUnits;
  }

  public List<String> tags() {
    return Collections.unmodifiableList(new ArrayList<String>(tags));
  }

  public List<String> categories() {
    return Collections.unmodifiableList(new ArrayList<String>(categories));
  }

  public List<EconomyCommodityObservationV1> commodities() {
    return commodities;
  }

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

  private static SxbCompanyEconomyEquityClosureContractEconomyIndustryObservationV1T candidate(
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
      OptionalLong permanentDamageMinorUnits,
      OptionalLong restartCostMinorUnits,
      Collection<String> tags,
      Collection<String> categories,
      Collection<EconomyCommodityObservationV1> commodities) {
    SxbCompanyEconomyEquityClosureContractEconomyIndustryObservationV1T target =
        new SxbCompanyEconomyEquityClosureContractEconomyIndustryObservationV1T();
    target.setMarketId(Objects.requireNonNull(marketId, "marketId"));
    target.setFactionId(Objects.requireNonNull(factionId, "factionId"));
    target.setIndustryId(Objects.requireNonNull(industryId, "industryId"));
    target.setIndustryName(Objects.requireNonNull(industryName, "industryName").orElse(null));
    Objects.requireNonNull(sourceQuantity, "sourceQuantity");
    target.setHasSourceQuantity(sourceQuantity.isPresent());
    target.setSourceQuantity(sourceQuantity.isPresent() ? sourceQuantity.getAsLong() : 0L);
    target.setKind(Objects.requireNonNull(kind, "kind").name());
    SxbCompanyEconomyEquityClosureContractEconomyOperationalEvidenceV1T evidence =
        new SxbCompanyEconomyEquityClosureContractEconomyOperationalEvidenceV1T();
    EconomyIndustryOperationalEvidenceV1 checkedEvidence =
        Objects.requireNonNull(operationalEvidence, "operationalEvidence");
    evidence.setPlayerOwned(checkedEvidence.playerOwned());
    evidence.setFunctional(checkedEvidence.functional());
    evidence.setDisrupted(checkedEvidence.disrupted());
    evidence.setBuilding(checkedEvidence.building());
    evidence.setUpgrading(checkedEvidence.upgrading());
    target.setOperationalEvidence(evidence);
    setOptionalLong(incomeMinorUnits, target::setHasIncomeMinorUnits, target::setIncomeMinorUnits);
    setOptionalLong(upkeepMinorUnits, target::setHasUpkeepMinorUnits, target::setUpkeepMinorUnits);
    setOptionalLong(
        disruptedDaysMilli, target::setHasDisruptedDaysMilli, target::setDisruptedDaysMilli);
    setOptionalLong(
        permanentDamageMinorUnits,
        target::setHasPermanentDamageMinorUnits,
        target::setPermanentDamageMinorUnits);
    setOptionalLong(
        restartCostMinorUnits,
        target::setHasRestartCostMinorUnits,
        target::setRestartCostMinorUnits);
    target.setTags(Objects.requireNonNull(tags, "tags").toArray(new String[0]));
    target.setCategories(Objects.requireNonNull(categories, "categories").toArray(new String[0]));
    Objects.requireNonNull(commodities, "commodities");
    SxbCompanyEconomyEquityClosureContractEconomyCommodityObservationV1T[] encodedCommodities =
        new SxbCompanyEconomyEquityClosureContractEconomyCommodityObservationV1T
            [commodities.size()];
    int index = 0;
    for (EconomyCommodityObservationV1 commodity : commodities) {
      encodedCommodities[index++] =
          EconomyCommodityObservationV1.encodeWire(Objects.requireNonNull(commodity, "commodity"));
    }
    target.setCommodities(encodedCommodities);
    return target;
  }

  private static SxbCompanyEconomyEquityClosureContractEconomyIndustryObservationV1T project(
      SxbCompanyEconomyEquityClosureContractEconomyIndustryObservationV1T candidate) {
    SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T request =
        org.sectorbourse.contracts.company.CompanyEconomyEquityContractProtocolV1.request(
            "ECONOMY_INDUSTRY_OBSERVATION");
    request.setEconomyIndustryObservation(candidate);
    SxbOp155ProjectCompanyEconomyEquityContractsResultV1T result =
        org.sectorbourse.contracts.company.CompanyEconomyEquityContractProtocolV1.project(request);
    if (result.getIndustryObservation() == null) {
      throw new IllegalStateException("economy industry observation projection is missing");
    }
    return result.getIndustryObservation();
  }

  private static void setOptionalLong(
      OptionalLong value,
      java.util.function.Consumer<Boolean> hasSetter,
      java.util.function.LongConsumer valueSetter) {
    Objects.requireNonNull(value, "optionalLong");
    hasSetter.accept(Boolean.valueOf(value.isPresent()));
    if (value.isPresent()) {
      valueSetter.accept(value.getAsLong());
    }
  }

  private static OptionalLong optionalLong(boolean present, long value) {
    return present ? OptionalLong.of(value) : OptionalLong.empty();
  }

  private static List<String> immutableStrings(String[] source, String label) {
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
