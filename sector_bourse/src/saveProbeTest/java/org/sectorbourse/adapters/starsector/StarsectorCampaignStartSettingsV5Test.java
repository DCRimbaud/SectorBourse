/*
 * 测试职责：验证旧 journal 搭配已迁移 MARKET v5 时仍可推断节奏和每手股数。
 * 边界：只使用丢弃式内存夹具，不读取游戏设置文件之外的正式存档或启动游戏。
 */
package org.sectorbourse.adapters.starsector;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Collections;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.CoreSessionRuntimeStateStoreMapper;
import org.sectorbourse.adapters.persistence.memory.SectorBourseJournalCodec;
import org.sectorbourse.bootstrap.runtime.CoreSessionBootstrapSpecV1;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntime;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntimeBootstrapFactory;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.journal.SectorBourseJournalSnapshotV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.opening.OpeningBalanceIntentJournalSnapshotV1;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.persistence.GenerationDomain;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.CampaignStartConfigurationV1;
import org.sectorbourse.contracts.runtime.CoreSessionRuntimeSealedSnapshotV1;
import org.sectorbourse.contracts.runtime.CoreSessionRuntimeSnapshotV1;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;
import org.sectorbourse.testfixtures.TestRuntimeCompositionIdentityPortV1;

/** 已迁移 v5 代次的旧 journal 配置推断回归。 */
class StarsectorCampaignStartSettingsV5Test {
  @Test
  void infersLegacyCadenceAndLotFromSealedMarketV5() {
    CoreSessionBootstrapSpecV1 spec =
        new CoreSessionBootstrapSpecV1(
            "campaign-start-v5",
            GenerationId.of(7L),
            "equity:campaign-start",
            100L,
            7,
            Price.ofRaw(100_000L),
            Price.ofRaw(99_990L),
            Price.ofRaw(100_010L),
            700L,
            100L,
            400L,
            impactPolicy(),
            reservationPolicy(),
            Collections.emptyList(),
            3L);
    Map<GenerationDomain, String> parts;
    try (CoreSessionRuntime runtime =
        CoreSessionRuntimeBootstrapFactory.create(
            spec,
            TestLedgerSnapshotDigestPortV1.INSTANCE,
            TestRuntimeCompositionIdentityPortV1.INSTANCE)) {
      CoreSessionRuntimeSnapshotV1 full = runtime.captureStateSnapshot();
      CoreSessionRuntimeSealedSnapshotV1 sealed =
          CoreSessionRuntimeSealedSnapshotV1.fromFull(
              full, full.fillPortfolio().primary().marketHistory().size());
      parts = CoreSessionRuntimeStateStoreMapper.encodeSealed(sealed, emptyJournalText());
    }

    assertEquals(5, CoreSessionRuntimeStateStoreMapper.marketEncodingVersion(parts));
    CampaignStartConfigurationV1 current =
        new CampaignStartConfigurationV1(
            1,
            100L,
            10_000_000L,
            Price.ofRaw(1_000_000L),
            true,
            100,
            EconomyCompanyProjectionPolicyV1.defaultPolicy(),
            "npc-equity-market-cap-anchor-v4",
            6_300_000_000L,
            20_000_000_000L,
            "3e5d97a1728cfe47935a0441ebc6313c851d7e49a1a50dd2eb50da4d2dfd9ef1");
    CampaignStartConfigurationV1 inferred =
        StarsectorCampaignStartSettings.inferLegacy(parts, current);
    assertEquals(7, inferred.ticksPerDay());
    assertEquals(3L, inferred.boardLotSize());
  }

  private static String emptyJournalText() {
    return SectorBourseJournalCodec.encode(
        new SectorBourseJournalSnapshotV1(
            new OpeningBalanceIntentJournalSnapshotV1(
                "opening-basis-v5-settings", Collections.emptyList())));
  }

  private static FillImpactTransitionPolicyV1 impactPolicy() {
    return FillImpactTransitionPolicyV1.create(
        RatePpm.ofUnitInterval(1_000_000L),
        RateBps.ofMinorUnits(20L),
        RateBps.ofMinorUnits(100L),
        RateBps.ofMinorUnits(0L),
        "campaign-start-v5-math");
  }

  private static OrderReservationPolicyV1 reservationPolicy() {
    return new OrderReservationPolicyV1(
        "campaign-start-v5-policy",
        RateBps.ofBps(100L),
        RateBps.ofBps(100L),
        RateBps.ofMinorUnits(0L),
        Money.zero());
  }
}
