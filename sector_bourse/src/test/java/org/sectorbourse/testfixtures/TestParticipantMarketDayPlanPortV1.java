/*
 * 测试职责：提供参与者上下文夹具使用的版本化默认资金流策略。
 * 边界：只存在于测试源码，不进入生产 JAR，不读取游戏 API、账户、订单或存档。
 */
package org.sectorbourse.testfixtures;

import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ParticipantFlowPolicyV1;

/** 测试专用默认参与者资金流策略。 */
public final class TestParticipantMarketDayPlanPortV1 {
  /** 无状态测试单例。 */
  public static final TestParticipantMarketDayPlanPortV1 INSTANCE =
      new TestParticipantMarketDayPlanPortV1();

  private TestParticipantMarketDayPlanPortV1() {}

  /** 返回当前版本化默认参与者资金流策略。 */
  public ParticipantFlowPolicyV1 currentDefaultPolicy() {
    return ParticipantFlowPolicyV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        2L,
        "participant-flow-v2",
        RatePpm.ofPpm(500_000L),
        RatePpm.ofUnitInterval(800_000L),
        RatePpm.ofUnitInterval(700_000L),
        RateBps.ofMinorUnits(5_000L),
        RateBps.ofMinorUnits(4_000L),
        RateBps.ofMinorUnits(3_000L),
        RateBps.ofMinorUnits(100_000L),
        RatePpm.ofUnitInterval(50_000L),
        RatePpm.ofUnitInterval(200_000L),
        RatePpm.ofUnitInterval(250_000L),
        RatePpm.ofUnitInterval(150_000L),
        RatePpm.ofUnitInterval(900_000L),
        RatePpm.ofUnitInterval(100_000L),
        Quantity.ofUnits(10_000L),
        RatePpm.ofUnitInterval(100_000L));
  }
}
