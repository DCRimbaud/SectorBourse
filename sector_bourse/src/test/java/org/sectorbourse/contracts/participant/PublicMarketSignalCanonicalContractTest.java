/*
 * 职责：验证仍由合同 DTO 持有的公开信号、批次哈希与物理损伤字段敏感性。
 * 边界：只使用不可变内存对象，不测试已迁入 Rust 的信号解释算法。
 */
package org.sectorbourse.contracts.participant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;

class PublicMarketSignalCanonicalContractTest {
  @Test
  void signalAndBatchHashesRecomputeAndSortBySourceHash() {
    PublicMarketSignalV1 first =
        signal("event-a", PublicMarketSignalKindV1.CAMPAIGN_EVENT, 2, 20000L, 5000L);
    PublicMarketSignalV1 second =
        signal("event-b", PublicMarketSignalKindV1.COMMODITY_DEFICIT, 2, 10000L, 1000L);
    PublicMarketSignalBatchV1 batch =
        new PublicMarketSignalBatchV1("equity:a", Arrays.asList(first, second));

    assertEquals(first.sourceHash(), PublicMarketSignalHashVerifier.recomputeSignalHash(first));
    assertEquals(batch.batchHash(), PublicMarketSignalHashVerifier.recomputeBatchHash(batch));
    assertTrue(
        batch.signals().get(0).sourceHash().compareTo(batch.signals().get(1).sourceHash()) < 0);
  }

  @Test
  void physicalDamageFieldsChangeTheCanonicalSignalHash() {
    PublicMarketSignalV1 noDamage =
        PublicMarketSignalV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            PublicMarketSignalKindV1.INDUSTRY_DISRUPTION,
            "damage-source",
            0L,
            "market-a",
            "faction-a",
            Optional.of("commodity-a"),
            RatePpm.ofPpm(10000L),
            RateBps.ofMinorUnits(-1_000_000L),
            RatePpm.ofUnitInterval(400000L),
            RatePpm.ofUnitInterval(200000L),
            RatePpm.ofUnitInterval(900000L),
            Optional.<RatePpm>empty(),
            Optional.<RatePpm>empty(),
            Optional.<RatePpm>empty(),
            Optional.<RatePpm>empty(),
            Optional.<RateBps>empty(),
            Optional.<RatePpm>empty(),
            5);
    PublicMarketSignalV1 damaged =
        PublicMarketSignalV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            PublicMarketSignalKindV1.INDUSTRY_DISRUPTION,
            "damage-source",
            0L,
            "market-a",
            "faction-a",
            Optional.of("commodity-a"),
            RatePpm.ofPpm(10000L),
            RateBps.ofMinorUnits(-1_000_000L),
            RatePpm.ofUnitInterval(400000L),
            RatePpm.ofUnitInterval(200000L),
            RatePpm.ofUnitInterval(900000L),
            Optional.of(RatePpm.ofUnitInterval(400000L)),
            Optional.of(RatePpm.ofUnitInterval(500000L)),
            Optional.of(RatePpm.ofUnitInterval(300000L)),
            Optional.of(RatePpm.ofUnitInterval(200000L)),
            Optional.of(RateBps.ofMinorUnits(1_500_000L)),
            Optional.of(RatePpm.ofUnitInterval(800000L)),
            5);

    assertNotEquals(noDamage.sourceHash(), damaged.sourceHash());
    assertEquals(damaged.sourceHash(), PublicMarketSignalHashVerifier.recomputeSignalHash(damaged));
  }

  private static PublicMarketSignalV1 signal(
      String sourceId,
      PublicMarketSignalKindV1 kind,
      int expiresAfterDays,
      long pressureBps,
      long attentionPpm) {
    return PublicMarketSignalV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        kind,
        sourceId,
        0L,
        "market-a",
        "faction-a",
        Optional.of("commodity-a"),
        RatePpm.ofPpm(attentionPpm),
        RateBps.ofMinorUnits(pressureBps),
        RatePpm.ofUnitInterval(250000L),
        RatePpm.ofUnitInterval(50000L),
        RatePpm.ofUnitInterval(250000L),
        expiresAfterDays);
  }
}
