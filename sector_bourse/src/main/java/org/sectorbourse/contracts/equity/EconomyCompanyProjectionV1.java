// 不可变运营公司投影：绑定公司标识、股权工具、派系-行业聚合键与语义行业角色。
// 不变量：工具必须关联被投影公司，聚合键必须匹配公司行业与派系，角色不得为未分类，
// 来源证据非空且三个指标聚合的来源计数必须与证据数量一致。
// 来源列表必须已按市场标识与分类哈希规范排序；投影哈希由 Rust owner 提供并只校验格式。
// 失败语义：校验不通过时抛出 IllegalArgumentException，对象保持不可构造状态。

package org.sectorbourse.contracts.equity;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.economy.EconomyAggregationKeyV1;
import org.sectorbourse.contracts.economy.EconomyAggregationKindV1;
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
  private final String projectionHash;

  /**
   * 创建一个经过校验的运营公司投影。
   *
   * @param company 稳定的公司标识
   * @param instrument 关联的股权工具
   * @param aggregationKey 来源派系-行业聚合键
   * @param role 语义行业角色
   * @param income 感知覆盖范围的月度收入聚合值
   * @param upkeep 感知覆盖范围的月度维护聚合值
   * @param disruption 感知覆盖范围的剩余中断聚合值
   * @param sources 来源市场、种类、生命周期和分类证据
   */
  public EconomyCompanyProjectionV1(
      CompanyIdentityV1 company,
      EquityInstrumentLinkV1 instrument,
      EconomyAggregationKeyV1 aggregationKey,
      EconomySectorRoleV1 role,
      EconomyMetricAggregateV1 income,
      EconomyMetricAggregateV1 upkeep,
      EconomyMetricAggregateV1 disruption,
      List<EconomyCompanyProjectionSourceV1> sources,
      String projectionHash) {
    this.company = Objects.requireNonNull(company, "company");
    this.instrument = Objects.requireNonNull(instrument, "instrument");
    this.aggregationKey = Objects.requireNonNull(aggregationKey, "aggregationKey");
    this.role = Objects.requireNonNull(role, "role");
    this.income = Objects.requireNonNull(income, "income");
    this.upkeep = Objects.requireNonNull(upkeep, "upkeep");
    this.disruption = Objects.requireNonNull(disruption, "disruption");
    this.sources = stableSources(sources);
    validateState();
    this.projectionHash = requireSha256(projectionHash, "projectionHash");
  }

  /**
   * 返回稳定的公司标识。
   *
   * @return 公司标识
   */
  public CompanyIdentityV1 company() {
    return company;
  }

  /**
   * 返回不可变的公司到工具的关联。
   *
   * @return 股权工具关联
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "EquityInstrumentLinkV1 and all nested contract values are immutable.")
  public EquityInstrumentLinkV1 instrument() {
    return instrument;
  }

  /**
   * 返回来源派系-行业聚合键。
   *
   * @return 聚合键
   */
  public EconomyAggregationKeyV1 aggregationKey() {
    return aggregationKey;
  }

  /**
   * 返回语义行业角色。
   *
   * @return 行业角色
   */
  public EconomySectorRoleV1 role() {
    return role;
  }

  /**
   * 返回感知覆盖范围的月度收入聚合值。
   *
   * @return 收入聚合值
   */
  public EconomyMetricAggregateV1 income() {
    return income;
  }

  /**
   * 返回感知覆盖范围的月度维护聚合值。
   *
   * @return 维护聚合值
   */
  public EconomyMetricAggregateV1 upkeep() {
    return upkeep;
  }

  /**
   * 返回感知覆盖范围的剩余中断聚合值。
   *
   * @return 中断聚合值
   */
  public EconomyMetricAggregateV1 disruption() {
    return disruption;
  }

  /**
   * 以确定性顺序返回来源市场标识。
   *
   * @return 不可变的市场标识
   */
  public List<String> marketIds() {
    TreeSet<String> ordered = new TreeSet<String>();
    for (EconomyCompanyProjectionSourceV1 source : sources) {
      ordered.add(source.marketId());
    }
    return Collections.unmodifiableList(new ArrayList<String>(ordered));
  }

  /**
   * 以确定性顺序返回保留的来源证据。
   *
   * @return 不可变的投影来源
   */
  public List<EconomyCompanyProjectionSourceV1> sources() {
    return Collections.unmodifiableList(new ArrayList<EconomyCompanyProjectionSourceV1>(sources));
  }

  /**
   * 以确定性顺序返回来源分类哈希。
   *
   * @return 不可变的分类哈希
   */
  public List<String> sourceClassificationHashes() {
    List<String> ordered = new ArrayList<String>(sources.size());
    for (EconomyCompanyProjectionSourceV1 source : sources) {
      ordered.add(source.classificationHash());
    }
    Collections.sort(ordered);
    return Collections.unmodifiableList(ordered);
  }

  /**
   * 返回规范投影哈希。
   *
   * @return 小写 SHA-256 投影哈希
   */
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

  private void validateState() {
    if (!instrument.company().equals(company)) {
      throw new IllegalArgumentException("instrument must link the projected company");
    }
    if (aggregationKey.kind() != EconomyAggregationKindV1.FACTION_SECTOR
        || !aggregationKey.aggregationIdentity().equals(company.normalizedSector())
        || company.aggregationKind() != CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM
            && company.aggregationKind() != CompanyAggregationKindV1.CATALOG_PORTABLE_COMPANY
        || !aggregationKey.normalizedFactionId().equalsIgnoreCase(company.factionId())) {
      throw new IllegalArgumentException("aggregation key must match the company sector");
    }
    if (role == EconomySectorRoleV1.UNCLASSIFIED) {
      throw new IllegalArgumentException("projected company role cannot be UNCLASSIFIED");
    }
    if (sources.isEmpty()) {
      throw new IllegalArgumentException("projection requires source evidence");
    }
    if (income.sourceCount() != sources.size()
        || upkeep.sourceCount() != sources.size()
        || disruption.sourceCount() != sources.size()) {
      throw new IllegalArgumentException("metric source counts must match classification evidence");
    }
  }

  private static List<EconomyCompanyProjectionSourceV1> stableSources(
      List<EconomyCompanyProjectionSourceV1> values) {
    Objects.requireNonNull(values, "sources");
    List<EconomyCompanyProjectionSourceV1> copied =
        new ArrayList<EconomyCompanyProjectionSourceV1>(values.size());
    for (EconomyCompanyProjectionSourceV1 value : values) {
      copied.add(Objects.requireNonNull(value, "source"));
    }
    Comparator<EconomyCompanyProjectionSourceV1> order =
        Comparator.comparing(EconomyCompanyProjectionSourceV1::marketId)
            .thenComparing(EconomyCompanyProjectionSourceV1::classificationHash);
    for (int index = 1; index < copied.size(); index++) {
      if (order.compare(copied.get(index - 1), copied.get(index)) > 0) {
        throw new IllegalArgumentException("projection sources must already be canonically sorted");
      }
    }
    return Collections.unmodifiableList(copied);
  }

  private static String requireSha256(String value, String field) {
    Objects.requireNonNull(value, field);
    if (!value.matches("[0-9a-f]{64}")) {
      throw new IllegalArgumentException(field + " must be a lower-case SHA-256 hash");
    }
    return value;
  }
}
