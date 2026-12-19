/*
 * 测试专用独立 oracle：仅用于跨语言冻结向量和规范哈希契约测试。
 * 边界：位于测试源码集，不进入生产 JAR，也不得被生产代码引用。
 */
package org.sectorbourse.contracts.equity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Set;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.economy.EconomyAggregationKeyV1;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.market.InstrumentSpec;

/** 测试专用规范哈希 oracle。 */
public final class EquityCanonicalHash {
  private static final char[] HEX = "0123456789abcdef".toCharArray();

  private EquityCanonicalHash() {}

  /** 计算工具链接规范哈希。 */
  public static String link(
      CompanyIdentityV1 company, InstrumentSpec instrumentSpec, long listingGameDay) {
    MessageDigest digest = digest();
    update(digest, "SXB_EQUITY_INSTRUMENT_LINK_V1");
    update(digest, company.companyId());
    update(digest, Long.toString(company.generation()));
    update(digest, instrumentSpec.instrumentId());
    update(digest, instrumentSpec.instrumentSpecHash());
    update(digest, Long.toString(listingGameDay));
    return finish(digest);
  }

  /** 计算投影政策规范哈希。 */
  public static String projectionPolicy(
      String policyVersion,
      Set<EconomySectorRoleV1> eligibleRoles,
      Set<EconomyIndustryKindV1> eligibleKinds,
      boolean allowPlayerOwned,
      boolean allowNonFunctional,
      boolean allowBuilding,
      boolean allowUpgrading) {
    MessageDigest digest = digest();
    update(digest, "SXB_EQUITY_COMPANY_PROJECTION_POLICY_V1");
    update(digest, policyVersion);
    for (EconomySectorRoleV1 role : eligibleRoles) {
      update(digest, role.name());
    }
    update(digest, Integer.toString(eligibleRoles.size()));
    for (EconomyIndustryKindV1 kind : eligibleKinds) {
      update(digest, kind.name());
    }
    update(digest, Integer.toString(eligibleKinds.size()));
    update(digest, Boolean.toString(allowPlayerOwned));
    update(digest, Boolean.toString(allowNonFunctional));
    update(digest, Boolean.toString(allowBuilding));
    update(digest, Boolean.toString(allowUpgrading));
    return finish(digest);
  }

  /** 计算指标聚合规范哈希。 */
  public static String metricAggregate(
      long knownSumMinorUnits, int sourceCount, int presentSourceCount) {
    MessageDigest digest = digest();
    update(digest, "SXB_EQUITY_METRIC_AGGREGATE_V1");
    update(digest, Long.toString(knownSumMinorUnits));
    update(digest, Integer.toString(sourceCount));
    update(digest, Integer.toString(presentSourceCount));
    return finish(digest);
  }

  /** 计算排除记录规范哈希。 */
  public static String exclusion(
      EconomyCompanyExclusionReasonV1 reason,
      String marketId,
      String industryId,
      String classificationHash,
      String aggregationKeyHash) {
    MessageDigest digest = digest();
    update(digest, "SXB_EQUITY_COMPANY_EXCLUSION_V1");
    update(digest, reason.name());
    update(digest, marketId);
    update(digest, industryId);
    update(digest, classificationHash);
    update(digest, aggregationKeyHash);
    return finish(digest);
  }

  /** 计算公司投影规范哈希。 */
  public static String projection(
      CompanyIdentityV1 company,
      EquityInstrumentLinkV1 instrument,
      EconomyAggregationKeyV1 aggregationKey,
      EconomySectorRoleV1 role,
      EconomyMetricAggregateV1 income,
      EconomyMetricAggregateV1 upkeep,
      EconomyMetricAggregateV1 disruption,
      List<EconomyCompanyProjectionSourceV1> sources) {
    return projection(
        company,
        instrument,
        aggregationKey,
        role,
        income.aggregateHash(),
        upkeep.aggregateHash(),
        disruption.aggregateHash(),
        sources);
  }

  /** 使用原始字段计算公司投影规范哈希。 */
  public static String projection(
      CompanyIdentityV1 company,
      EquityInstrumentLinkV1 instrument,
      EconomyAggregationKeyV1 aggregationKey,
      EconomySectorRoleV1 role,
      long incomeSum,
      int incomeSourceCount,
      int incomePresentCount,
      long upkeepSum,
      int upkeepSourceCount,
      int upkeepPresentCount,
      long disruptionSum,
      int disruptionSourceCount,
      int disruptionPresentCount,
      List<EconomyCompanyProjectionSourceV1> sources) {
    return projection(
        company,
        instrument,
        aggregationKey,
        role,
        metricAggregate(incomeSum, incomeSourceCount, incomePresentCount),
        metricAggregate(upkeepSum, upkeepSourceCount, upkeepPresentCount),
        metricAggregate(disruptionSum, disruptionSourceCount, disruptionPresentCount),
        sources);
  }

  private static String projection(
      CompanyIdentityV1 company,
      EquityInstrumentLinkV1 instrument,
      EconomyAggregationKeyV1 aggregationKey,
      EconomySectorRoleV1 role,
      String incomeHash,
      String upkeepHash,
      String disruptionHash,
      List<EconomyCompanyProjectionSourceV1> sources) {
    MessageDigest digest = digest();
    update(digest, "SXB_EQUITY_COMPANY_PROJECTION_V1");
    update(digest, company.companyId());
    update(digest, Long.toString(company.generation()));
    update(digest, instrument.linkHash());
    update(digest, aggregationKey.keyHash());
    update(digest, role.name());
    update(digest, incomeHash);
    update(digest, upkeepHash);
    update(digest, disruptionHash);
    update(digest, Integer.toString(sources.size()));
    for (EconomyCompanyProjectionSourceV1 source : sources) {
      update(digest, source.marketId());
      update(digest, source.classificationHash());
      update(digest, source.kind().name());
      update(digest, Boolean.toString(source.operationalEvidence().playerOwned()));
      update(digest, Boolean.toString(source.operationalEvidence().functional()));
      update(digest, Boolean.toString(source.operationalEvidence().disrupted()));
      update(digest, Boolean.toString(source.operationalEvidence().building()));
      update(digest, Boolean.toString(source.operationalEvidence().upgrading()));
    }
    return finish(digest);
  }

  /** 计算投影批次规范哈希。 */
  public static String projectionBatch(
      String inputClassificationHash,
      int inputClassificationCount,
      EconomyCompanyProjectionPolicyV1 policy,
      List<EconomyCompanyProjectionV1> companies,
      List<EconomyCompanyExclusionV1> exclusions) {
    MessageDigest digest = digest();
    update(digest, "SXB_EQUITY_COMPANY_PROJECTION_BATCH_V1");
    update(digest, inputClassificationHash);
    update(digest, Integer.toString(inputClassificationCount));
    update(digest, policy.policyHash());
    update(digest, Integer.toString(companies.size()));
    for (EconomyCompanyProjectionV1 company : companies) {
      update(digest, company.projectionHash());
    }
    update(digest, Integer.toString(exclusions.size()));
    for (EconomyCompanyExclusionV1 exclusion : exclusions) {
      update(digest, exclusion.exclusionHash());
    }
    return finish(digest);
  }

  private static MessageDigest digest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
  }

  private static void update(MessageDigest digest, String value) {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    digest.update((byte) (bytes.length >>> 24));
    digest.update((byte) (bytes.length >>> 16));
    digest.update((byte) (bytes.length >>> 8));
    digest.update((byte) bytes.length);
    digest.update(bytes);
  }

  private static String finish(MessageDigest digest) {
    byte[] encoded = digest.digest();
    char[] output = new char[encoded.length * 2];
    for (int index = 0; index < encoded.length; index++) {
      int value = encoded[index] & 0xff;
      output[index * 2] = HEX[value >>> 4];
      output[index * 2 + 1] = HEX[value & 0x0f];
    }
    return new String(output);
  }
}
