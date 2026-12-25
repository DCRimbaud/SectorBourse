/*
 * 职责：承载 Rust ABI155 已闭合校验并计算 classificationHash 的行业分类 DTO。
 * 边界：状态闭包、聚合键一致性、候选规则排序与哈希全部由 Rust 单源完成。
 */
package org.sectorbourse.contracts.economy;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractEconomySectorClassificationV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractEconomySectorDefinitionV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsResultV1T;

/** 对单条原始行业观察结果的不可变语义分类。 */
public final class EconomySectorClassificationV1 {
  private final EconomyIndustryObservationV1 observation;
  private final EconomyClassificationStatusV1 status;
  private final Optional<EconomySectorDefinitionV1> sector;
  private final Optional<String> selectedRuleKey;
  private final List<String> candidateRuleKeys;
  private final EconomyAggregationKeyV1 aggregationKey;
  private final String classificationHash;

  public static EconomySectorClassificationV1 classified(
      EconomyIndustryObservationV1 observation,
      EconomySectorDefinitionV1 sector,
      String selectedRuleKey,
      Collection<String> candidateRuleKeys,
      EconomyAggregationKeyV1 aggregationKey) {
    return project(
        EconomyClassificationStatusV1.CLASSIFIED,
        observation,
        Optional.of(Objects.requireNonNull(sector, "sector")),
        Optional.of(Objects.requireNonNull(selectedRuleKey, "selectedRuleKey")),
        candidateRuleKeys,
        aggregationKey);
  }

  public static EconomySectorClassificationV1 unclassified(
      EconomyIndustryObservationV1 observation, EconomyAggregationKeyV1 aggregationKey) {
    return project(
        EconomyClassificationStatusV1.UNCLASSIFIED,
        observation,
        Optional.<EconomySectorDefinitionV1>empty(),
        Optional.<String>empty(),
        Collections.<String>emptyList(),
        aggregationKey);
  }

  public static EconomySectorClassificationV1 conflict(
      EconomyIndustryObservationV1 observation,
      Collection<String> candidateRuleKeys,
      EconomyAggregationKeyV1 aggregationKey) {
    return project(
        EconomyClassificationStatusV1.CONFLICT,
        observation,
        Optional.<EconomySectorDefinitionV1>empty(),
        Optional.<String>empty(),
        candidateRuleKeys,
        aggregationKey);
  }

  private EconomySectorClassificationV1(
      SxbCompanyEconomyEquityClosureContractEconomySectorClassificationV1T source) {
    SxbCompanyEconomyEquityClosureContractEconomySectorDefinitionV1T sectorWire =
        source.getSector();
    this.observation =
        EconomyIndustryObservationV1.fromWire(
            Objects.requireNonNull(source.getObservation(), "observation"));
    this.status = EconomyClassificationStatusV1.valueOf(source.getStatus());
    this.sector =
        sectorWire == null
            ? Optional.<EconomySectorDefinitionV1>empty()
            : Optional.of(
                EconomySectorDefinitionV1.fromAuthoritativeFields(
                    sectorWire.getSectorId(),
                    EconomySectorRoleV1.valueOf(sectorWire.getRole()),
                    sectorWire.getDefinitionHash()));
    this.selectedRuleKey = Optional.ofNullable(source.getSelectedRuleKey());
    this.candidateRuleKeys = immutableStrings(source.getCandidateRuleKeys(), "candidateRuleKeys");
    this.aggregationKey =
        EconomyAggregationKeyV1.fromWire(
            Objects.requireNonNull(source.getAggregationKey(), "aggregationKey"));
    this.classificationHash =
        Objects.requireNonNull(source.getClassificationHash(), "classificationHash");
  }

  private EconomySectorClassificationV1(
      EconomyIndustryObservationV1 observation,
      EconomyClassificationStatusV1 status,
      Optional<EconomySectorDefinitionV1> sector,
      Optional<String> selectedRuleKey,
      List<String> candidateRuleKeys,
      EconomyAggregationKeyV1 aggregationKey,
      String classificationHash) {
    this.observation = Objects.requireNonNull(observation, "observation");
    this.status = Objects.requireNonNull(status, "status");
    this.sector = Objects.requireNonNull(sector, "sector");
    this.selectedRuleKey = Objects.requireNonNull(selectedRuleKey, "selectedRuleKey");
    this.candidateRuleKeys = Collections.unmodifiableList(new ArrayList<String>(candidateRuleKeys));
    this.aggregationKey = Objects.requireNonNull(aggregationKey, "aggregationKey");
    this.classificationHash = Objects.requireNonNull(classificationHash, "classificationHash");
  }

  /** 原样映射 Rust 已闭合分类字段与哈希。 */
  public static EconomySectorClassificationV1 fromAuthoritativeFields(
      EconomyIndustryObservationV1 observation,
      EconomyClassificationStatusV1 status,
      Optional<EconomySectorDefinitionV1> sector,
      Optional<String> selectedRuleKey,
      List<String> candidateRuleKeys,
      EconomyAggregationKeyV1 aggregationKey,
      String classificationHash) {
    return new EconomySectorClassificationV1(
        observation,
        status,
        sector,
        selectedRuleKey,
        candidateRuleKeys,
        aggregationKey,
        classificationHash);
  }

  static SxbCompanyEconomyEquityClosureContractEconomySectorClassificationV1T encodeWire(
      EconomySectorClassificationV1 value) {
    return candidate(
        value.observation,
        value.status,
        value.sector,
        value.selectedRuleKey,
        value.candidateRuleKeys,
        value.aggregationKey);
  }

  static EconomySectorClassificationV1 fromWire(
      SxbCompanyEconomyEquityClosureContractEconomySectorClassificationV1T source) {
    return new EconomySectorClassificationV1(source);
  }

  public EconomyIndustryObservationV1 observation() {
    return observation;
  }

  public EconomyClassificationStatusV1 status() {
    return status;
  }

  public Optional<EconomySectorDefinitionV1> sector() {
    return sector;
  }

  public Optional<String> selectedRuleKey() {
    return selectedRuleKey;
  }

  public List<String> candidateRuleKeys() {
    return Collections.unmodifiableList(new ArrayList<String>(candidateRuleKeys));
  }

  public EconomyAggregationKeyV1 aggregationKey() {
    return aggregationKey;
  }

  public EconomySectorRoleV1 role() {
    return sector.isPresent() ? sector.get().role() : EconomySectorRoleV1.UNCLASSIFIED;
  }

  public Optional<String> sectorId() {
    return sector.isPresent() ? Optional.of(sector.get().sectorId()) : Optional.<String>empty();
  }

  public String classificationHash() {
    return classificationHash;
  }

  private static EconomySectorClassificationV1 project(
      EconomyClassificationStatusV1 status,
      EconomyIndustryObservationV1 observation,
      Optional<EconomySectorDefinitionV1> sector,
      Optional<String> selectedRuleKey,
      Collection<String> candidateRuleKeys,
      EconomyAggregationKeyV1 aggregationKey) {
    SxbCompanyEconomyEquityClosureContractEconomySectorClassificationV1T payload =
        candidate(
            Objects.requireNonNull(observation, "observation"),
            Objects.requireNonNull(status, "status"),
            Objects.requireNonNull(sector, "sector"),
            Objects.requireNonNull(selectedRuleKey, "selectedRuleKey"),
            Objects.requireNonNull(candidateRuleKeys, "candidateRuleKeys"),
            Objects.requireNonNull(aggregationKey, "aggregationKey"));
    SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T request =
        org.sectorbourse.contracts.company.CompanyEconomyEquityContractProtocolV1.request(
            "ECONOMY_SECTOR_CLASSIFICATION");
    request.setEconomySectorClassification(payload);
    SxbOp155ProjectCompanyEconomyEquityContractsResultV1T result =
        org.sectorbourse.contracts.company.CompanyEconomyEquityContractProtocolV1.project(request);
    if (result.getSectorClassification() == null) {
      throw new IllegalStateException("economy sector classification projection is missing");
    }
    return new EconomySectorClassificationV1(result.getSectorClassification());
  }

  private static SxbCompanyEconomyEquityClosureContractEconomySectorClassificationV1T candidate(
      EconomyIndustryObservationV1 observation,
      EconomyClassificationStatusV1 status,
      Optional<EconomySectorDefinitionV1> sector,
      Optional<String> selectedRuleKey,
      Collection<String> candidateRuleKeys,
      EconomyAggregationKeyV1 aggregationKey) {
    SxbCompanyEconomyEquityClosureContractEconomySectorClassificationV1T target =
        new SxbCompanyEconomyEquityClosureContractEconomySectorClassificationV1T();
    target.setObservation(EconomyIndustryObservationV1.encodeWire(observation));
    target.setStatus(status.name());
    Objects.requireNonNull(sector, "sector")
        .ifPresent(value -> target.setSector(EconomySectorDefinitionV1.encodeWire(value)));
    target.setSelectedRuleKey(
        Objects.requireNonNull(selectedRuleKey, "selectedRuleKey").orElse(null));
    target.setCandidateRuleKeys(
        Objects.requireNonNull(candidateRuleKeys, "candidateRuleKeys").toArray(new String[0]));
    target.setAggregationKey(EconomyAggregationKeyV1.encodeWire(aggregationKey));
    return target;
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
