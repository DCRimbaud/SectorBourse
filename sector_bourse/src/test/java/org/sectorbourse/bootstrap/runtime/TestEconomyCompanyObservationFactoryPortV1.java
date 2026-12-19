/*
 * 职责：为纯 Java planner 测试提供最小观察端口夹具。
 * 边界：只生成构造扫描状态所需的确定性内存观察，不进入生产代码，不读取游戏或存档。
 */
package org.sectorbourse.bootstrap.runtime;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyMarketObservationV1;
import org.sectorbourse.contracts.company.CompanyMarketOwnership;
import org.sectorbourse.contracts.company.CompanyMarketVisibility;
import org.sectorbourse.contracts.company.CompanyObservationBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionSourceV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.modules.equity.EconomyCompanyObservationFactoryPortV1;

final class TestEconomyCompanyObservationFactoryPortV1
    implements EconomyCompanyObservationFactoryPortV1 {
  static final TestEconomyCompanyObservationFactoryPortV1 INSTANCE =
      new TestEconomyCompanyObservationFactoryPortV1();

  private TestEconomyCompanyObservationFactoryPortV1() {}

  @Override
  public List<CompanyMarketObservationV1> observations(EconomyCompanyProjectionV1 projection) {
    Map<String, List<EconomyCompanyProjectionSourceV1>> byMarket =
        new TreeMap<String, List<EconomyCompanyProjectionSourceV1>>();
    for (EconomyCompanyProjectionSourceV1 source : projection.sources()) {
      byMarket.computeIfAbsent(source.marketId(), ignored -> new ArrayList<>()).add(source);
    }
    int sourceCount = Math.max(1, projection.sources().size());
    long perSourceFlow = Math.max(0L, projection.income().knownSumMinorUnits() / sourceCount);
    List<CompanyMarketObservationV1> observations =
        new ArrayList<CompanyMarketObservationV1>(byMarket.size());
    for (Map.Entry<String, List<EconomyCompanyProjectionSourceV1>> entry : byMarket.entrySet()) {
      boolean playerOwned = false;
      boolean activeEconomy = false;
      for (EconomyCompanyProjectionSourceV1 source : entry.getValue()) {
        playerOwned |= source.operationalEvidence().playerOwned();
        activeEconomy |=
            source.operationalEvidence().functional() && !source.operationalEvidence().disrupted();
      }
      String fingerprint = fingerprint(entry.getKey(), projection.projectionHash());
      long economicFlow = Math.multiplyExact(perSourceFlow, entry.getValue().size());
      observations.add(
          new CompanyMarketObservationV1(
              entry.getKey(),
              "eqm-" + fingerprint.substring(0, 24),
              fingerprint,
              playerOwned
                  ? Optional.<String>empty()
                  : Optional.of(projection.company().factionId()),
              playerOwned ? CompanyMarketOwnership.PLAYER : CompanyMarketOwnership.NPC,
              CompanyMarketVisibility.VISIBLE,
              projection.company().normalizedSector(),
              true,
              RatePpm.ofUnitInterval(1_000_000L),
              economicFlow,
              economicFlow,
              true,
              activeEconomy,
              1L,
              false));
    }
    return observations;
  }

  @Override
  public CompanyObservationBatchV1 create(
      EconomyCompanyProjectionBatchV1 projections,
      long gameDay,
      long captureSequence,
      boolean baselineReady,
      Set<String> expectedMarketIds) {
    throw new AssertionError("planner tests must not build full observation batches");
  }

  @Override
  public CompanyObservationBatchV1 createFallback(
      CompanyIdentityV1 company,
      String marketId,
      String sourceEvidenceHash,
      boolean playerOwned,
      long gameDay,
      boolean baselineReady) {
    throw new AssertionError("planner tests must not build fallback observation batches");
  }

  private static String fingerprint(String marketId, String projectionHash) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      digest.update((byte) 0);
      digest.update("TEST_COMPANY_OBSERVATION_V1".getBytes(StandardCharsets.UTF_8));
      digest.update(marketId.getBytes(StandardCharsets.UTF_8));
      digest.update(projectionHash.getBytes(StandardCharsets.UTF_8));
      byte[] encoded = digest.digest();
      StringBuilder result = new StringBuilder(64);
      for (byte value : encoded) {
        result.append(Character.forDigit((value >>> 4) & 0x0f, 16));
        result.append(Character.forDigit(value & 0x0f, 16));
      }
      return result.toString();
    } catch (NoSuchAlgorithmException failure) {
      throw new IllegalStateException("SHA-256 is unavailable", failure);
    }
  }
}
