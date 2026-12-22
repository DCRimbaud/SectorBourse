/*
 * 测试职责：验证派生模型时点只读取已提交 context 的开放输入和策略，并保持确定性。
 * 边界：不启动游戏、不读取正式存档，不把模型投影当作持久化 tick 事实。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;
import org.sectorbourse.modules.participant.TestPublicMarketSignalInterpreterPortV1;
import org.sectorbourse.testfixtures.ParticipantTestContextFactoryV1;
import org.sectorbourse.testfixtures.TestParticipantFlowCalculatorV1;

class ParticipantDerivedTickProjectionV1Test {
  @Test
  void derivesOneDeterministicTickWithoutChangingTheCommittedContext() {
    PublicMarketSignalV1 signal =
        PublicMarketSignalV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            PublicMarketSignalKindV1.INDUSTRY_DISRUPTION,
            "readable-source",
            10L,
            "market-a",
            "hegemony",
            Optional.of("vanilla:ore"),
            RatePpm.ofPpm(200_000L),
            RateBps.ofMinorUnits(-2_000_000L),
            RatePpm.ofUnitInterval(250_000L),
            RatePpm.ofUnitInterval(50_000L),
            RatePpm.ofUnitInterval(800_000L),
            7);
    ParticipantMarketContextV1 context =
        ParticipantTestContextFactoryV1.context(
            "equity:a", 10L, java.util.Collections.singletonList(signal));

    ParticipantDerivedTickProjectionV1.ResultV1 first =
        ParticipantDerivedTickProjectionV1.project(
                context,
                repeat('5'),
                repeat('6'),
                Quantity.ofUnits(1_000_000L),
                2L,
                TestPublicMarketSignalInterpreterPortV1.INSTANCE,
                TestParticipantFlowCalculatorV1.INSTANCE)
            .get();
    ParticipantDerivedTickProjectionV1.ResultV1 second =
        ParticipantDerivedTickProjectionV1.project(
                context,
                repeat('5'),
                repeat('6'),
                Quantity.ofUnits(1_000_000L),
                2L,
                TestPublicMarketSignalInterpreterPortV1.INSTANCE,
                TestParticipantFlowCalculatorV1.INSTANCE)
            .get();

    assertEquals(1, first.activeSourceCount());
    assertTrue(first.eventApplied());
    assertEquals(2L, first.projection().observation().tick());
    assertEquals(
        first.projection().observation().observationHash(),
        second.projection().observation().observationHash());
    assertEquals(
        first.projection().liquidityInput().inputHash(),
        second.projection().liquidityInput().inputHash());
  }

  private static String repeat(char value) {
    return new String(new char[64]).replace('\0', value);
  }
}
