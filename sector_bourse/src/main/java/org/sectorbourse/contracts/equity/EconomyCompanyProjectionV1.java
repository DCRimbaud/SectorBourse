/*
 * 职责：承载 Rust ABI102/ABI155 已闭合校验的运营公司投影 DTO。
 * 边界：资格、聚合、排序、来源覆盖与 projectHash 由 Rust 单源完成，Java 只保存不可变值。
 */
package org.sectorbourse.contracts.equity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.economy.EconomyAggregationKeyV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;

/** 由分类后的实体经济证据支撑的不可变运营公司投影。 */
public final class EconomyCompanyProjectionV1 {
  private final CompanyIdentityV1 company;
  private final EquityInstrumentLinkV1 instrument;
  private final EconomyAggregationKeyV1 aggregationKey;
  private final EconomySectorRoleV1 role;
  private final EconomyMetricAggregateV1 income;
  private final EconomyMetricAggregateV1 upkeep;
  private final EconomyMetricAggregateV1 disruption;
  private final List<EconomyCompanyProjectionSourceV1> sources;
  private final List<String> marketIds;
  private final List<String> sourceClassificationHashes;
  private final String projectionHash;

  private EconomyCompanyProjectionV1(
      CompanyIdentityV1 company,
      EquityInstrumentLinkV1 instrument,
      EconomyAggregationKeyV1 aggregationKey,
      EconomySectorRoleV1 role,
      EconomyMetricAggregateV1 income,
      EconomyMetricAggregateV1 upkeep,
      EconomyMetricAggregateV1 disruption,
      List<EconomyCompanyProjectionSourceV1> sources,
      List<String> marketIds,
      List<String> sourceClassificationHashes,
      String projectionHash) {
    this.company = Objects.requireNonNull(company, "company");
    this.instrument = Objects.requireNonNull(instrument, "instrument");
    this.aggregationKey = Objects.requireNonNull(aggregationKey, "aggregationKey");
    this.role = Objects.requireNonNull(role, "role");
    this.income = Objects.requireNonNull(income, "income");
    this.upkeep = Objects.requireNonNull(upkeep, "upkeep");
    this.disruption = Objects.requireNonNull(disruption, "disruption");
    this.sources =
        Collections.unmodifiableList(
            new ArrayList<EconomyCompanyProjectionSourceV1>(
                Objects.requireNonNull(sources, "sources")));
    this.marketIds =
        Collections.unmodifiableList(
            new ArrayList<String>(Objects.requireNonNull(marketIds, "marketIds")));
    this.sourceClassificationHashes =
        Collections.unmodifiableList(
            new ArrayList<String>(
                Objects.requireNonNull(sourceClassificationHashes, "sourceClassificationHashes")));
    this.projectionHash = Objects.requireNonNull(projectionHash, "projectionHash");
  }

  /** 原样映射 Rust 已排序、已校验的投影字段与派生列表。 */
  public static EconomyCompanyProjectionV1 fromAuthoritativeFields(
      CompanyIdentityV1 company,
      EquityInstrumentLinkV1 instrument,
      EconomyAggregationKeyV1 aggregationKey,
      EconomySectorRoleV1 role,
      EconomyMetricAggregateV1 income,
      EconomyMetricAggregateV1 upkeep,
      EconomyMetricAggregateV1 disruption,
      List<EconomyCompanyProjectionSourceV1> sources,
      List<String> marketIds,
      List<String> sourceClassificationHashes,
      String projectionHash) {
    return new EconomyCompanyProjectionV1(
        company,
        instrument,
        aggregationKey,
        role,
        income,
        upkeep,
        disruption,
        sources,
        marketIds,
        sourceClassificationHashes,
        projectionHash);
  }

  public CompanyIdentityV1 company() {
    return company;
  }

  public EquityInstrumentLinkV1 instrument() {
    return instrument;
  }

  public EconomyAggregationKeyV1 aggregationKey() {
    return aggregationKey;
  }

  public EconomySectorRoleV1 role() {
    return role;
  }

  public EconomyMetricAggregateV1 income() {
    return income;
  }

  public EconomyMetricAggregateV1 upkeep() {
    return upkeep;
  }

  public EconomyMetricAggregateV1 disruption() {
    return disruption;
  }

  public List<String> marketIds() {
    return Collections.unmodifiableList(new ArrayList<String>(marketIds));
  }

  public List<EconomyCompanyProjectionSourceV1> sources() {
    return Collections.unmodifiableList(new ArrayList<EconomyCompanyProjectionSourceV1>(sources));
  }

  public List<String> sourceClassificationHashes() {
    return Collections.unmodifiableList(new ArrayList<String>(sourceClassificationHashes));
  }

  public String projectionHash() {
    return projectionHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof EconomyCompanyProjectionV1)) {
      return false;
    }
    EconomyCompanyProjectionV1 that = (EconomyCompanyProjectionV1) other;
    return company.equals(that.company)
        && instrument.equals(that.instrument)
        && aggregationKey.equals(that.aggregationKey)
        && role == that.role
        && income.equals(that.income)
        && upkeep.equals(that.upkeep)
        && disruption.equals(that.disruption)
        && sources.equals(that.sources);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        company, instrument, aggregationKey, role, income, upkeep, disruption, sources);
  }
}
